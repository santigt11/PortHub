package dev.porthub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.ports.FileAccess
import dev.porthub.vault.Browse
import dev.porthub.vault.Folders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * PortHub's own way to choose a folder or zip. Android's picker can't be used with a controller: its D-pad doesn't reach "Use this folder".
 * It lists shared storage itself, so it needs file access; without it, it asks for that and offers Android's picker.
 */
@Composable
internal fun FileBrowser() {
    val imports = PortHubApp.services.imports
    val browse by imports.browse.collectAsStateWithLifecycle()
    browse?.let { FileBrowser(it, imports::chosen, imports::pickWithAndroid) { imports.browse.value = null } }
}

@Composable
private fun FileBrowser(browse: Browse, choose: (File) -> Unit, android: () -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(FileAccess.granted(ctx)) }
    LifecycleResumeEffect(Unit) { granted = FileAccess.granted(ctx); onPauseOrDispose {} }
    val what = if (browse.zip) "ZIP archive" else "folder"
    if (!granted) return PanelDialog(close, bottom = true) {
        val first = remember { FocusRequester() }
        FocusFirst(first)
        InfoPanel("File access for controllers", "To browse for a $what with your controller, PortHub needs to see the files on this device.", icon = Icons.Outlined.FolderOpen)
        Text("Android calls this permission \"${FileAccess.label}\". You can turn it off again in Android's settings.")
        Text("Android's own file picker works without it, but may need the touchscreen.", color = PanelColors.subtle)
        LinkText("Not now", arrow = false, onClick = close)
        SecondaryButton("Use Android's file picker", onClick = android)
        PrimaryButton("Allow file access", Modifier.focusRequester(first)) { ctx.startActivity(FileAccess.settingsIntent(ctx)) }
    }

    val roots = remember { Folders.roots(ctx) }
    /** Where the player is; empty: the list of storages. */
    var at by rememberSaveable { mutableStateOf(roots.firstOrNull()?.second?.path.orEmpty()) }
    /** The folder just left by going up, which gets the focus back. */
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    /** What the names in this folder have to hold; null: no search. */
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }
    fun open(path: String) { from = null; query = null; at = path }
    fun up() {
        if (query != null) { query = null; return }
        // The storages have their own buttons, so there's nothing above one.
        if (at.isEmpty() || roots.any { it.second.path == at }) return close()
        from = at
        at = File(at).parent.orEmpty()
    }
    PanelDialog({ up() }, rememberScrollState(), bottom = true, scrolls = false) { Column(
        Modifier.onPreviewKeyEvent { if (Gamepad.button(it) == Gamepad.Button.Y) { query = query.orEmpty(); true } else false }, Arrangement.spacedBy(10.dp),
    ) {
        val wide = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
        LaunchedEffect(query != null) { if (query != null) { withFrameNanos { }; runCatching { field.requestFocus() } } }
        val shown by produceState<Pair<String, Folders.Listed>?>(null, at) { value = at to withContext(Dispatchers.IO) { Folders.list(at, browse.zip) } }
        val list = shown?.takeIf { it.first == at }?.second?.let { l ->
            val q = query?.trim().orEmpty()
            if (q.isEmpty()) l else Folders.Listed(l.folders.filter { it.name.contains(q, true) }, l.zips.filter { it.name.contains(q, true) }, l.readable)
        }
        val root = roots.firstOrNull { at == it.second.path || at.startsWith(it.second.path + "/") }
        val title: @Composable (Modifier) -> Unit = { Text(if (browse.zip) "Choose a ZIP archive" else "Choose a game folder", it, style = MaterialTheme.typography.titleLarge) }
        // One press to the other storage, from any folder.
        val storages: @Composable () -> Unit = { if (root != null && roots.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            roots.forEachIndexed { i, r ->
                FilterChip(
                    r == root, { open(r.second.path) }, { Text(r.first, maxLines = 1) }, Modifier.focusRing(RoundedCornerShape(8.dp)),
                    leadingIcon = { Icon(if (i == 0) Icons.Outlined.PhoneAndroid else Icons.Outlined.SdCard, null, Modifier.size(18.dp)) },
                )
            }
        } }
        // Sideways there's little height, and it's for the list.
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { title(Modifier.weight(1f)); storages() }
        else { title(Modifier); storages() }
        if (query != null) SearchField(query.orEmpty(), { query = it }, field, { query = null }, Modifier.fillMaxWidth())
        else Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp), tint = PanelColors.subtle)
            Text(
                if (root == null) "Where is it?" else (root.first + at.removePrefix(root.second.path).replace("/", " / ")),
                Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "Current location: " + (root?.first ?: "none") + at.removePrefix(root?.second?.path.orEmpty()) },
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.StartEllipsis,
            )
            IconButton({ query = "" }, Modifier.buttonRing().size(Dim.touch)) { Icon(Icons.Outlined.Search, "Search this folder", Modifier.size(20.dp)) }
        }
        key(at) {
            val first = remember { FocusRequester() }
            // Sideways it's above the list: below it, a controller would have to pass every folder.
            val use: @Composable () -> Unit = {
                if (!browse.zip && root != null && at != root.second.path && list?.readable == true)
                    // By name: the folder the player is in, not the one the ring is on.
                    PrimaryButton("Use \"${File(at).name}\" folder", if (list.folders.isEmpty()) Modifier.focusRequester(first) else Modifier) { choose(File(at)) }
            }
            if (wide) use()
            if (root == null || list == null) Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                if (root == null) FocusFirst(first)
                if (root == null) roots.forEachIndexed { i, (name, dir) ->
                    val here = if (from == null) i == 0 else dir.path == from
                    IconRow(if (i == 0) Icons.Outlined.PhoneAndroid else Icons.Outlined.SdCard, name, "%.1f GB free".format(dir.usableSpace / 1e9), if (here) Modifier.focusRequester(first) else Modifier) { open(dir.path) }
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                // Typing must not lose the focus to the list.
                if (query == null) FocusFirst(first)
                val target = list.folders.indexOfFirst { it.path == from }.takeIf { it >= 0 }
                val none = list.folders.isEmpty() && list.zips.isEmpty()
                val above = (if (at != root.second.path) 1 else 0) + (if (none) 1 else 0) + list.zips.size
                // The folder just left is on screen from the start, or it couldn't take the focus.
                val rows = rememberLazyListState(target?.let { maxOf(0, above + it - 1) } ?: 0)
                LazyColumn(Modifier.weight(1f), rows, PaddingValues(vertical = 6.dp)) {
                    if (at != root.second.path) item { IconRow(Icons.Outlined.ArrowUpward, "Parent folder", null, tint = PanelColors.subtle) { query = null; up() } }
                    if (none) item { Text(if (query?.isNotBlank() == true) "Nothing here has that in its name." else if (list.readable) (if (browse.zip) "No folders or ZIP archives in here." else "No folders in here.") else "Android doesn't let apps look in here.", Modifier.padding(10.dp), color = PanelColors.subtle) }
                    itemsIndexed(list.zips, { _, f -> f.path }) { i, f ->
                        IconRow(Icons.Outlined.FolderZip, f.name, size(f.length()), if (i == 0 && target == null) Modifier.focusRequester(first) else Modifier, MaterialTheme.colorScheme.primary) { choose(f) }
                    }
                    itemsIndexed(list.folders, { _, f -> f.path }) { i, f ->
                        val here = if (target != null) i == target else i == 0 && list.zips.isEmpty()
                        IconRow(Icons.Outlined.Folder, f.name, null, if (here) Modifier.focusRequester(first) else Modifier) { open(f.path) }
                    }
                }
            }
            if (!wide) use()
        }
        val links: @Composable () -> Unit = {
            LinkText("Cancel", arrow = false, onClick = close)
            LinkText("Use Android's file picker", arrow = false, color = MaterialTheme.colorScheme.primary, onClick = android)
        }
        val hints: @Composable () -> Unit = { if (rememberHasGamepad()) listOf("A" to "Open", "B" to if (root == null || at == root.second.path) "Close" else "Back", "Y" to "Search").forEach { (key, does) ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { KeyHint(key); Text(does, style = MaterialTheme.typography.bodyMedium, maxLines = 1) }
        } }
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { links(); Spacer(Modifier.weight(1f)); hints() }
        else { Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { hints() }; Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { links() } }
    } }
}

private fun size(bytes: Long) = when { bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9); bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"; else -> "under 1 MB" }
