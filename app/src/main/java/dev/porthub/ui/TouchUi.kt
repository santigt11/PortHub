package dev.porthub.ui

import android.hardware.input.InputManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.porthub.PortHubApp
import dev.porthub.ports.PortStatus
import dev.porthub.ports.Recipe
import dev.porthub.touch.TouchControl
import dev.porthub.touch.TouchEdit
import dev.porthub.touch.TouchOverlay
import dev.porthub.touch.TouchProfile
import dev.porthub.touch.TouchSettings
import dev.porthub.touch.TouchView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Settings → Controller & touch: the one touch layout every game follows unless that game keeps a layout
 * of its own. Saving it delivers it to each installed game app that hasn't changed its own layout.
 */
@Composable
internal fun GlobalTouchSetting() {
    val s = PortHubApp.services
    var kept by remember { mutableStateOf<TouchSettings?>(null) }
    LaunchedEffect(Unit) { kept = s.actions.globalTouchSettings() }
    Text(
        "One layout for every game, saved in PortHub. A game uses it unless you change that game's own " +
            "layout in its Controls tab or in the game's quick menu.",
        style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
    )
    val settings = kept
    if (settings == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else key(settings) {
        TouchEditor(settings) { changed -> s.actions.saveGlobalTouch(changed) }
    }
}

/** The touch controls of one game, in its Controls tab. Unchanged, it takes the global layout from Settings. */
@Composable
internal fun TouchSetting(recipe: Recipe, installed: Boolean, status: Result<PortStatus?>?, onSetUp: () -> Unit) {
    val s = PortHubApp.services
    val scope = rememberCoroutineScope()
    var kept by remember(recipe.id) { mutableStateOf<Result<TouchSettings?>?>(null) }
    var custom by remember(recipe.id) { mutableStateOf(s.actions.gameTouchCustom(recipe)) }
    var version by remember(recipe.id) { mutableIntStateOf(0) }
    val ready = status?.getOrNull()?.touch == true
    LaunchedEffect(recipe.id, ready, version) { if (ready) kept = Result.success(s.actions.gameTouchSettings(recipe)) }
    Text(
        "This game's own layout. If it isn't changed here, it follows Settings → Controller & touch and takes " +
            "the global layout when it opens.",
        style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
    )
    when {
        !installed -> Text("Set the game up first. Its touch controls can be changed here after that.", color = PanelColors.subtle)
        status == null || (ready && kept == null) -> LinearProgressIndicator(Modifier.fillMaxWidth())
        !ready -> {
            Text("This game was set up before it had touch controls. Set it up again to use them; your saves stay.", color = PanelColors.subtle)
            PanelButton("Set up again", onSetUp, primary = true)
        }
        else -> {
            val settings = kept?.getOrNull()
            if (settings == null) Text("The game's app didn't answer. Close this page and open it again.", color = PanelColors.subtle)
            else {
                key(settings) {
                    TouchEditor(settings) { changed ->
                        if (s.actions.portStatus(recipe)?.running == true) "The game is open. Quit it first, or use the PortHub button in the game."
                        else {
                            val error = s.actions.saveGameTouch(recipe, changed)
                            if (error == null) { kept = Result.success(changed); custom = s.actions.gameTouchCustom(recipe) }
                            error
                        }
                    }
                }
                if (custom) {
                    Text("This game keeps its own layout; other games still follow the global one.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    PanelButton("Use the global layout", {
                        scope.launch {
                            if (s.actions.useGlobalTouch(recipe)) {
                                kept = Result.success(s.actions.gameTouchSettings(recipe))
                                custom = false
                            }
                        }
                    })
                }
            }
        }
    }
}

private val COLORS = listOf("Usual" to -1, "Green" to 0x3E8E5A, "Red" to 0xA8404E, "Blue" to 0x3F6BB5, "Yellow" to 0x9C7A1E, "Grey" to 0x55555F)

/** V7 page 35. [onSave] returns what went wrong, or null. */
@Composable
internal fun TouchEditor(saved: TouchSettings, onSave: suspend (TouchSettings) -> String?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { saved.copy() }
    var edit by remember { mutableStateOf(TouchEdit(settings.profile())) }
    // The touch classes are plain Java, shared with the games: this counts up whenever something in them changed.
    var tick by remember { mutableIntStateOf(0) }
    var kept by remember { mutableStateOf(saved.toJson()) }
    var testing by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    fun touched() { tick++; said = null }
    /** Puts the layout being edited into the settings, before another one is looked at or all are saved. */
    fun keep() { settings.profiles[settings.active] = edit.profile() }
    fun show(index: Int) { settings.active = index; edit = TouchEdit(settings.profile()); touched() }
    fun add(p: TouchProfile) = try { keep(); settings.add(p); show(settings.active) } catch (e: IllegalArgumentException) { said = e.message }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(TouchSettings.export(edit.profile()).toByteArray()) } }.isSuccess }
            said = if (ok) "Exported ${edit.profile().name}." else "That file can't be written."
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)!!.use { i -> i.readNBytesMost(TouchSettings.MOST_CHARS * 2) }.decodeToString() }.getOrNull()
            }
            try { add(TouchSettings.importProfile(text ?: throw IllegalArgumentException("That file can't be read."))) } catch (e: IllegalArgumentException) { said = e.message }
        }
    }
    val profile = remember(tick, edit) { edit.profile() }
    val control = remember(tick, edit) { edit.control() }
    val changed = remember(tick, edit, kept) { keep(); settings.toJson() != kept }

    if (naming) PanelDialog({ naming = false }) {
        var name by remember { mutableStateOf(profile.name) }
        Text("Name this layout", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true)
        PanelButton("Save name", { TouchSettings.text(name, 30).takeIf { it.isNotEmpty() }?.let { edit.begin(); edit.profile().name = it; touched() }; naming = false }, primary = true)
        PanelButton("Cancel", { naming = false })
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Touch controller editor", Modifier.weight(1f), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Link("Reset") {
            val preset = TouchProfile.presets().firstOrNull { it.name == edit.profile().name } ?: TouchProfile.presets().first()
            edit.replace(preset); touched()
        }
    }
    // The shape of this device held sideways, so the layout looks as it will in the game.
    val shape = ctx.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels).toFloat() / minOf(it.widthPixels, it.heightPixels) }.coerceIn(1.3f, 2.4f)
    val canvas: @Composable (Modifier) -> Unit = { size ->
        Box(size.aspectRatio(shape).clip(RoundedCornerShape(10.dp)).background(Color(0xFF26313D)), Alignment.Center) {
            Box(Modifier.fillMaxSize(0.4f).background(Color(0xFF303D4B), RoundedCornerShape(6.dp)), Alignment.Center) {
                Text(if (testing) pressed.ifEmpty { "Press a control" } else "GAME VIEW", color = PanelColors.subtle, fontWeight = FontWeight.Bold)
            }
            AndroidView({ c ->
                TouchView(c, edit.profile(), object : TouchView.Listener {
                    override fun pad(buttons: Int, axes: FloatArray) { pressed = inputNames(buttons, axes) }
                    override fun edited() { touched() }
                })
            }, Modifier.fillMaxSize(), update = { v ->
                // Reading them here has the view follow both.
                val e = edit; val test = testing; tick
                if (test) { if (v.tag != e.profile()) { v.edit(null); v.use(e.profile()); v.tag = e.profile() } }
                else { if (v.tag != e) { v.edit(e); v.tag = e }; v.invalidate() }
            })
        }
    }
    val basics: @Composable () -> Unit = {
        Text(if (testing) "Try the controls. Nothing is sent to a game." else "Drag to move  /  Select a control to resize or remap", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)

        val presets = remember { TouchProfile.presets() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) {
                val mine = settings.profiles.mapIndexed { i, p -> if (i == settings.active) profile.name else p.name }
                Picker("Layout", mine + presets.map { "Add: ${it.name}" } + listOf("Add: copy of this one", "Rename", "Delete this layout", "Import", "Export"), settings.active, { i ->
                    when (val extra = i - mine.size) {
                        in Int.MIN_VALUE..-1 -> { keep(); show(i) }
                        in presets.indices -> add(presets[extra].copy())
                        presets.size -> add(edit.profile().copy())
                        presets.size + 1 -> naming = true
                        presets.size + 2 -> if (mine.size == 1) said = "This is the only layout." else { settings.profiles.removeAt(settings.active); show(0) }
                        presets.size + 3 -> runCatching { importer.launch(arrayOf("*/*")) }.onFailure { said = "This device has no file picker." }
                        else -> runCatching { exporter.launch("${profile.name.replace(Regex("[^A-Za-z0-9 _-]"), "")} touch layout.json") }.onFailure { said = "This device has no file picker." }
                    }
                }) { open -> Text("Preset: ${profile.name}", Modifier.focusRing(PanelItemShape).clip(PanelItemShape).clickable(onClickLabel = "Choose a layout", onClick = open).padding(vertical = 12.dp, horizontal = 4.dp)) }
            }
            Text("Opacity ${(profile.opacity * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
        }
        Feel("Opacity", profile.opacity, 0.1f..1f, named = false, onStart = edit::begin) { edit.profile().opacity = it; touched() }
    }
    val checks: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Check("Enable touch controller", remember(tick) { settings.on }) { settings.on = it; touched() }
            Check("Hide with physical controller", remember(tick) { settings.hideWithPad }) { settings.hideWithPad = it; touched() }
            Check("Vibrate on touch", profile.haptics) { edit.begin(); edit.profile().haptics = it; touched() }
            Check("Snap to grid", remember(tick, edit) { edit.snap }) { edit.snap = it; tick++ }
        }
    }
    val config = LocalConfiguration.current
    val inspector: @Composable () -> Unit = { if (control != null && !testing) ControlCard(edit, control, ::touched) }
    // Held sideways, the whole layout stays in view and what can be changed about it goes beside it, scrolling on its own.
    if (config.screenWidthDp > config.screenHeightDp) BoxWithConstraints(Modifier.fillMaxWidth()) {
        val high = minOf((config.screenHeightDp * 0.56f).dp, maxWidth * 0.6f / shape)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            canvas(Modifier.height(high))
            Column(Modifier.weight(1f).height(high).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { inspector(); basics(); checks() }
        }
    } else {
        canvas(Modifier.fillMaxWidth())
        inspector()
        basics()
        checks()
    }

    Rows(listOf(
        { Feel("Dead zone ${(profile.deadzone * 100).roundToInt()}%", profile.deadzone, 0f..0.5f, onStart = edit::begin) { edit.profile().deadzone = it; touched() } },
        { Feel("Stick sensitivity ${(profile.sensitivity * 100).roundToInt()}%", profile.sensitivity, 0.5f..2f, onStart = edit::begin) { edit.profile().sensitivity = it; touched() } },
    ))
    val inputs = ctx.getSystemService(InputManager::class.java)
    if (remember(tick) { settings.on && settings.hideWithPad && TouchOverlay.padConnected(inputs) })
        Text("This device has a controller, so the touch controls stay hidden in the game.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(Modifier.weight(1f)) {
            val kinds = listOf("D-pad" to (TouchControl.DPAD to "DPAD"), "Left stick" to (TouchControl.STICK to "LEFT"), "Right stick" to (TouchControl.STICK to "RIGHT")) +
                TouchControl.BUTTONS.map { TouchControl.display(it) to (TouchControl.BUTTON to it) }
            Picker("Add control", kinds.map { it.first }, -1, { i ->
                if (edit.add(kinds[i].second.first, kinds[i].second.second)) touched() else said = "A layout can have ${TouchProfile.MOST_CONTROLS} controls."
            }) { open -> Link("Add control", !testing, open) }
            Link("Undo", !testing && remember(tick, edit) { edit.canUndo() }) { edit.undo(); touched() }
            Link("Redo", !testing && remember(tick, edit) { edit.canRedo() }) { edit.redo(); touched() }
            Link(if (testing) "Stop testing" else "Test inputs") { testing = !testing; pressed = "" }
        }
        PanelButton(if (changed) "Save layout" else "Saved", {
            saving = true
            scope.launch {
                try {
                    keep()
                    val now = settings.copy()
                    said = onSave(now)
                    if (said == null) { kept = now.toJson(); Toast.makeText(ctx, "Saved. Every game uses it the next time it's opened.", Toast.LENGTH_SHORT).show() }
                } finally { saving = false }
            }
        }, Modifier.width(160.dp), primary = changed, enabled = changed && !saving)
    }
    if (said != null) Text(said!!, color = MaterialTheme.colorScheme.tertiary)
}

/** The selected control: what it does, its name, colour and size. */
@Composable
private fun ControlCard(edit: TouchEdit, c: TouchControl, touched: () -> Unit) {
    val binds = TouchControl.binds(c.kind)
    val menu = c.kind == TouchControl.MENU
    Column(Modifier.fillMaxWidth().background(PanelColors.item.copy(alpha = 0.6f), PanelItemShape).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Rows(buildList {
            if (binds.size > 1) add {

                Picker("Does", binds.map { TouchControl.display(it) }, binds.indexOf(c.bind), { i -> edit.begin(); edit.control()?.bind = binds[i]; touched() }) { open -> SettingRow("Does", TouchControl.display(c.bind), onClick = open) }
            }
            if (!menu) add {
                var label by remember(edit, edit.selected) { mutableStateOf(c.label.orEmpty()) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Label", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    OutlinedTextField(label, { t ->
                        label = TouchSettings.text(t, 8)
                        if (label != edit.control()?.label.orEmpty()) { edit.begin(); edit.control()?.label = label; touched() }
                    }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(c.bind) })
                }
            }
            add {
                val at = COLORS.indexOfFirst { it.second == c.color }
                Picker("Colour", COLORS.map { it.first }, at, { i -> edit.begin(); edit.control()?.color = COLORS[i].second; touched() }) { open ->
                    SettingRow("Colour", COLORS.getOrNull(at)?.first ?: "Its own", onClick = open)
                }
            }
            add { Feel("Size ${(c.size * 100).roundToInt()}%", c.size, TouchControl.SMALLEST..TouchControl.BIGGEST, onStart = edit::begin) { edit.resize(it); touched() } }
        })
        if (!menu) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Link("Duplicate") { if (edit.duplicate()) touched() }
            Link("Delete") { if (edit.delete()) touched() }
        } else Text("Opens the quick menu in the game. It can be moved, but not deleted.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    }
}

/** A slider. [onStart] runs once before a change, so undo takes the whole drag back. */
@Composable
private fun Feel(label: String, value: Float, range: ClosedFloatingPointRange<Float>, named: Boolean = true, onStart: () -> Unit, onChange: (Float) -> Unit) = Column {
    var dragging by remember { mutableStateOf(false) }
    if (named) Text(label, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    Slider(value, { if (!dragging) { dragging = true; onStart() }; onChange((it * 100).roundToInt() / 100f) }, Modifier.focusRing(PanelItemShape), valueRange = range, onValueChangeFinished = { dragging = false })
}

@Composable
private fun Check(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.focusRing(PanelItemShape).clip(PanelItemShape).toggleable(on, role = Role.Checkbox, onValueChange = onChange).heightIn(min = 44.dp).padding(end = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Checkbox(on, onCheckedChange = null)
    Text(label, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Link(label: String, enabled: Boolean = true, onClick: () -> Unit) = Text(
    label, Modifier.focusRing(PanelItemShape).clip(PanelItemShape).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 12.dp),
    color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.4f), fontWeight = FontWeight.SemiBold,
)

/** "A, LT, left stick 80%" for the test. */
private fun inputNames(buttons: Int, axes: FloatArray): String = buildList {
    val names = listOf("A", "B", "X", "Y", "SELECT", "GUIDE", "START", "L3", "R3", "LB", "RB", "up", "down", "left", "right")
    names.forEachIndexed { i, n -> if (buttons shr i and 1 == 1) add(n) }
    if (axes[4] > 0) add("LT")
    if (axes[5] > 0) add("RT")
    fun stick(name: String, x: Float, y: Float) { val m = kotlin.math.hypot(x, y); if (m > 0) add("$name ${(m * 100).roundToInt()}%") }
    stick("left stick", axes[0], axes[1])
    stick("right stick", axes[2], axes[3])
}.joinToString()

private fun java.io.InputStream.readNBytesMost(most: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < most) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
    return out.toByteArray()
}
