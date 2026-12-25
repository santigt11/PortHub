package dev.porthub.ui

import androidx.compose.material.icons.outlined.Settings
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.JobState
import dev.porthub.PortHubApp
import dev.porthub.ports.ConfigFile
import dev.porthub.ports.ConfigFiles
import dev.porthub.ports.GameSettings
import dev.porthub.ports.Mod
import dev.porthub.ports.ModFolder
import dev.porthub.ports.ModOption
import dev.porthub.ports.OptionSpec
import dev.porthub.ports.OptionTab
import dev.porthub.ports.PortStatus
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The tabs of a game's settings, after the plan's UI references (V7 pages 32 and 34). A tab with nothing to offer isn't shown. */
internal enum class SettingsTab(val label: String) { GRAPHICS("Graphics"), CONTROLS("Controls"), MODS("Mods"), SAVES("Saves"), ADVANCED("Advanced") }

@Composable
internal fun SettingsCog(open: Boolean, onClick: () -> Unit) = IconButton(onClick, Modifier.focusRing(CircleShape)) {
    Icon(Icons.Outlined.Settings, if (open) "Close game settings" else "Game settings", tint = Color.White)
}

/**
 * A game's settings, in place of its page below the title bar. [recipes]: its installed ports, or the one Set up would
 * install. [entry] goes to the selected tab, for the first D-pad press; [steps] moves -1 or 1 tab (L1 and R1).
 */
@Composable
internal fun GameSettingsPage(
    game: LibraryGame, recipes: List<Recipe>, installed: List<Recipe>, entry: FocusRequester, steps: Flow<Int>, onSetUp: (Recipe) -> Unit, onDone: () -> Unit,
) {
    val s = PortHubApp.services
    val actions = s.actions
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    var recipeId by rememberSaveable(game.key) { mutableStateOf(recipes.first().id) }
    val r = recipes.firstOrNull { it.id == recipeId } ?: recipes.first()
    val here = r in installed
    var changed by remember { mutableIntStateOf(0) }
    val values = remember(r, changed) { s.gameSettings.values(r) }
    // Sent on every visit too: an app that was uninstalled in between has forgotten them.
    // Null until the app has answered; then the settings it follows, or null inside when it's too old to say.
    val follows by produceState<Result<Set<String>?>?>(null, r.id, changed, here) { if (here) value = Result.success(actions.sendSettings(r)) }
    val old = follows?.let { it.getOrNull() == null } ?: false
    // An option the game's app wouldn't follow isn't shown. One that isn't known yet is.
    val options = r.settings?.usable(r).orEmpty().filter { o -> follows?.getOrNull()?.containsAll(o.runner) ?: true }
    val ownDriver = r.drivers && s.drivers.supported()
    // Games on Unity's player have no way to load another driver yet, on a device that could.
    val laterDriver = !r.drivers && r.unity != null && s.drivers.supported()
    var driversChanged by remember { mutableIntStateOf(0) }
    // Null until the app has answered. Sent on every visit, like the settings.
    val status by produceState<Result<PortStatus?>?>(null, r.id, driversChanged, here) {
        if (here) value = Result.success((if (ownDriver) actions.sendDriver(r) else null) ?: actions.portStatus(r))
    }
    val modFolder = remember(r, game) { actions.mods(game, r) }
    val modInstaller = remember(r) { actions.modInstaller(r) }
    var modsChanged by remember { mutableIntStateOf(0) }
    // Null: no mod loader PortHub can reach, or it hasn't made its folder yet.
    val mods by produceState<List<Mod>?>(null, r.id, here, modsChanged) { value = withContext(Dispatchers.IO) { modFolder?.takeIf { here && (it.exists() || modInstaller != null) }?.list() } }
    var configsChanged by remember { mutableIntStateOf(0) }
    var configError by remember(r) { mutableStateOf<String?>(null) }
    val configs by produceState(emptyList<ConfigFile>(), r.id, here, configsChanged) { value = if (here) withContext(Dispatchers.IO) { actions.configs(game, r) } else emptyList() }
    // Settings the recipe names in the game's own files, where the file has them.
    val fileOptions = remember(configs) { r.config?.options.orEmpty().mapNotNull { o -> actions.configOf(o, configs)?.let { o to it } } }
    val changes = rememberCoroutineScope()
    fun changeConfig(what: ConfigFiles.() -> Unit) {
        changes.launch {
            configError = withContext(Dispatchers.IO) { runCatching { actions.configFiles.what() }.exceptionOrNull()?.let { it.message ?: "That didn't work" } }
            configsChanged += 1
        }
    }
    val tabs = SettingsTab.entries.filter {
        when (it) {
            SettingsTab.GRAPHICS -> ownDriver || laterDriver || options.any { o -> o.tab == OptionTab.GRAPHICS } || configs.isNotEmpty()
            SettingsTab.CONTROLS -> r.touch || options.any { o -> o.tab == OptionTab.CONTROLS } || fileOptions.any { (o, _) -> o.tab == OptionTab.CONTROLS }
            SettingsTab.MODS -> mods != null
            SettingsTab.SAVES -> here && (game.store == dev.porthub.store.Store.STEAM || game.store == dev.porthub.store.Store.GOG)
            SettingsTab.ADVANCED -> true
        }
    }
    var wanted by rememberSaveable(game.key) { mutableStateOf<SettingsTab?>(null) }
    val tab = wanted?.takeIf { it in tabs } ?: tabs.first()
    val step by rememberUpdatedState { by: Int -> tabs.getOrNull(tabs.indexOf(tab) + by)?.let { wanted = it } }
    LaunchedEffect(steps) { steps.collect { step(it) } }
    var saves by remember { mutableStateOf<SavesPage?>(null) }
    saves?.let { CloudSavesPanel(game, listOf(r), start = it) { saves = null } }

    SettingsFrame(r.name, recipes.map { it.name }, { recipeId = recipes[it].id }, tabs, tab, { wanted = it }, entry,
        onReset = { s.gameSettings.reset(r); changed += 1; if (ownDriver) { s.drivers.setForGame(r, null); driversChanged += 1 } }
            .takeIf { tab == SettingsTab.GRAPHICS && (ownDriver || options.any { o -> o.tab == OptionTab.GRAPHICS }) || tab == SettingsTab.CONTROLS && options.any { o -> o.tab == OptionTab.CONTROLS } },
    ) {
        when (tab) {
            SettingsTab.GRAPHICS, SettingsTab.CONTROLS -> {
                if (tab == SettingsTab.GRAPHICS && ownDriver) DriverSetting(
                    r, here, status, driversChanged, onSetUp = { onSetUp(r); onDone() }, onChanged = { driversChanged += 1 },
                )
                if (tab == SettingsTab.GRAPHICS && laterDriver) FlatRow("Graphics driver", later = "Android's own. Choosing another isn't ready for this game yet.")
                if (tab == SettingsTab.CONTROLS && r.touch) TouchSetting(r, here, status, onSetUp = { onSetUp(r); onDone() })
                if (old || options.isNotEmpty()) OptionsTab(
                    options.filter { (it.tab == OptionTab.GRAPHICS) == (tab == SettingsTab.GRAPHICS) }, values,
                    waiting = remember(r, changed) { s.gameSettings.waiting(r, GameSettings.LAUNCH) },
                    homeApp = remember(r, changed) { actions.hasHomeApp(r) && s.gameSettings.waiting(r, GameSettings.HOME) },
                    onHomeApp = { actions.addToHomeScreen(game, r); onDone() },
                    old = old && tab == SettingsTab.GRAPHICS, onSetUp = { onSetUp(r); onDone() },
                ) { o, v -> s.gameSettings.set(r, o, v); changed += 1 }
                ConfigOptions(fileOptions.filter { (o, _) -> (o.tab == OptionTab.GRAPHICS) == (tab == SettingsTab.GRAPHICS) }, configError) { file, choice -> changeConfig { set(file, choice) } }
                if (tab == SettingsTab.GRAPHICS && configs.isNotEmpty()) {
                    var editing by remember(r) { mutableStateOf(false) }
                    if (editing) ConfigDialog(configs, { actions.configFiles.changed(it) }, configError, onSet = { f, o, v -> changeConfig { set(f, mapOf(o.path to v)) } },
                        onRestore = { f -> changeConfig { restore(f) } }) { editing = false }
                    SettingRow("Config files", configs.singleOrNull()?.file?.name ?: "${configs.size} files, like ${configs.first().file.name}") { editing = true }
                }
            }
            SettingsTab.MODS -> {
                val scope = rememberCoroutineScope()
                var error by remember(r) { mutableStateOf<String?>(null) }
                fun change(what: ModFolder.() -> Unit) {
                    val folder = modFolder ?: return
                    scope.launch {
                        error = withContext(Dispatchers.IO) { runCatching { folder.what() }.exceptionOrNull()?.let { it.message ?: "That didn't work" } }
                        modsChanged += 1
                    }
                }
                val edited by produceState(emptySet<String>(), mods) { value = withContext(Dispatchers.IO) { mods.orEmpty().filter { modFolder?.changed(it.id) == true }.map { it.id }.toSet() } }
                ModsTab(mods.orEmpty(), edited, error, onSwitch = { m, on -> change { set(m.id, on) } },
                    onOption = { m, o, v -> change { setOption(m.id, o, v) } }, onRestore = { m -> change { restore(m.id) } }, loader = modInstaller == null)
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) change {
                        val name = ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }.orEmpty().substringBeforeLast('.')
                        ctx.contentResolver.openInputStream(uri)!!.use { add(it, name) }
                    }
                }
                val canTurnBackOn by produceState(false, mods) { value = withContext(Dispatchers.IO) { modFolder?.canTurnBackOn() == true } }
                @Composable fun buttons(busy: Boolean) {
                    PanelButton("Add a mod (${modFolder?.adds ?: "ZIP"})", { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, enabled = !busy)
                    if (canTurnBackOn) PanelButton("Turn the mods back on", { change { backOn() } }, enabled = !busy)
                    else if (mods.orEmpty().any { it.on }) PanelButton("Turn all mods off", { change { allOff() } }, enabled = !busy)
                }
                if (modInstaller == null) buttons(false) else {
                    val job = jobs[actions.modsKey(r)]
                    val waiting by produceState(false, mods, job?.running) { value = withContext(Dispatchers.IO) { modInstaller.waiting() } }
                    val busy = job?.running == true
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    (job?.error ?: job?.message?.takeIf { busy || !waiting })?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = if (job?.error != null) MaterialTheme.colorScheme.error else PanelColors.subtle)
                    }
                    if (waiting && !busy) Text("The game doesn't have these changes yet. Close it, then tap Apply mods.", color = MaterialTheme.colorScheme.primary)
                    PanelButton("Apply mods", { actions.applyMods(r) }, primary = waiting, enabled = waiting && !busy)
                    buttons(busy)
                }
            }
            SettingsTab.SAVES -> SavesTab(
                store = game.store, can = r.syncsSaves, upload = r.canUploadSaves(game.store), status = rememberSaveStatus(game, remember(r) { listOf(r) }, cloud = here),
                onSync = { saves = SavesPage.MAIN }, onBackups = { saves = SavesPage.BACKUPS }, onLocal = { saves = SavesPage.LOCAL },
            )
            SettingsTab.ADVANCED -> {
                val cleared = jobs[actions.cacheKey(r)]
                val cache by produceState(0L, r.id, cleared?.running) { value = withContext(Dispatchers.IO) { actions.buildCacheBytes(r) } }
                val safeStart = rememberSafeStart(r, game)
                val versions = remember(r, game) { actions.versions(r, game) }
                val chosen = remember(r, game, changed) { actions.branchFor(r, game) }
                val inPlace by produceState<String?>(null, r.id, here, jobs[actions.setupKey(r)]?.running) {
                    value = if (here) withContext(Dispatchers.IO) { actions.branchInPlace(r, game) } else null
                }
                val profile by s.device.profile.collectAsStateWithLifecycle()
                val players = remember(r, profile) { s.device.runtime(r, r.unity?.runtime.orEmpty()).options.filter { it.blocks.isEmpty() } }
                val runsAs by produceState<String?>(null, r.id, here, jobs[actions.setupKey(r)]?.running) {
                    value = if (here) withContext(Dispatchers.IO) { s.installer.knownPackage(r)?.let(s.installer::runsAs) } else null
                }
                AdvancedTab(
                    builds = r.ownApp || r.godot != null || r.embed != null, installed = here, cache = cache,
                    jobs = listOfNotNull(jobs[actions.setupKey(r)], jobs[actions.reportKey(r)], cleared),
                    onSetUp = { onSetUp(r) }.takeIf { r.unavailable == null && (!game.isUnowned || PortHubApp.services.vault.source(game) != null) },
                    onClear = { actions.clearBuildCache(r) }, onReport = { actions.reviewReport(game, r) },
                    onSafe = safeStart.takeIf { here && actions.canStartSafe(r, status?.getOrNull()) },
                    version = versions.indexOfFirst { it.branch == chosen }.takeIf { it >= 0 }?.let { now ->
                        VersionChoice(versions.map { it.label }, now, waiting = inPlace != null && inPlace != chosen) {
                            s.gameSettings.setBranch(r, versions[it].branch); changed += 1
                        }
                    },
                    player = players.indexOfFirst { it.id == r.unity?.runtime }.takeIf { it >= 0 && players.size > 1 }?.let { now ->
                        val bits = r.unity?.player?.abi?.let(dev.porthub.device.RuntimeResolver::bits)
                        VersionChoice(players.map { it.name }, now, waiting = runsAs != null && runsAs != bits) { s.gameSettings.setRuntime(r, players[it].id) }
                    },
                )
            }
        }
    }
}

/** Title, tab strip and bottom buttons around a tab's [content]. */
@Composable
internal fun SettingsFrame(
    port: String, ports: List<String>, onPort: (Int) -> Unit, tabs: List<SettingsTab>, tab: SettingsTab, onTab: (SettingsTab) -> Unit,
    entry: FocusRequester, onReset: (() -> Unit)?, content: @Composable () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
    // All of them in view on a phone held upright; on a smaller screen the strip scrolls.
    val tabWidth = ((minOf(maxWidth, 840.dp) - 40.dp) / tabs.size).coerceIn(72.dp, 104.dp)
    CompositionLocalProvider(LocalContentColor provides Color.White) { Column(
        Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 10.dp),
    ) {
        val under: @Composable () -> Unit = {
            if (ports.size > 1) Picker("$port / Profile", ports, ports.indexOf(port), onPort) { open ->
                Row(Modifier.focusRing(PanelItemShape).clip(PanelItemShape).clickable(onClick = open).padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$port / Profile", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    Icon(Icons.Filled.KeyboardArrowDown, "Choose the port", tint = MaterialTheme.colorScheme.primary)
                }
            } else Text("$port / Profile", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        }
        under()
        Row(Modifier.fillMaxWidth().sideScroll().selectableGroup()) {
            for (t in tabs) PageTab(t.label, t == tab, tabWidth, if (t == tab) Modifier.focusRequester(entry) else Modifier) { onTab(t) }
        }
        HorizontalDivider(color = PanelColors.item)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            content()
            // Choices are kept as they're made, so there's nothing to save.
            if (onReset != null) LinkText("Reset profile", arrow = false, onClick = onReset)
        }
    } }
}

@Composable
private fun PageTab(label: String, selected: Boolean, width: Dp, modifier: Modifier, onClick: () -> Unit) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) view.bringIntoView() }
    val ink = MaterialTheme.colorScheme.primary
    Box(
        modifier.bringIntoViewRequester(view).focusRing(RoundedCornerShape(8.dp)).selectable(selected, role = Role.Tab, onClick = onClick).heightIn(min = 48.dp).widthIn(min = width).width(androidx.compose.foundation.layout.IntrinsicSize.Max),
        Alignment.Center,
    ) {
        Text(label, Modifier.padding(horizontal = 8.dp), maxLines = 1, style = MaterialTheme.typography.titleSmall.copy(letterSpacing = 0.sp), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, color = if (selected) ink else PanelColors.subtle)
        if (selected) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(ink, CircleShape))
    }
}

/** Puts settings side by side when there's room, one below the other when there isn't. */
@Composable
internal fun Rows(items: List<@Composable () -> Unit>) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = if (maxWidth >= 560.dp) 2 else 1
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (line in items.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (item in line) Box(Modifier.weight(1f)) { item() }
            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Settings one below the other, with thin lines between them (V4 design, page 8). */
@Composable
internal fun FlatRows(items: List<@Composable () -> Unit>) = Column { for (item in items) item() }

/** A setting. Without [onClick] it's only told, and has no arrow. */
@Composable
internal fun SettingRow(label: String, value: String, enabled: Boolean = true, onClick: (() -> Unit)?) = FlatRow(label, value, enabled = enabled, onClick = onClick)

/** [button] with a menu of [choices] under it. */
@Composable
internal fun Picker(label: String, choices: List<String>, selected: Int, onPick: (Int) -> Unit, button: @Composable (open: () -> Unit) -> Unit) = Box {
    var open by remember(label) { mutableStateOf(false) }
    button { open = true }
    DropdownMenu(open, { open = false }, containerColor = PanelColors.panel) {
        choices.forEachIndexed { i, c ->
            DropdownMenuItem(
                { Text(c, color = if (i == selected) MaterialTheme.colorScheme.primary else Color.White, fontWeight = if (i == selected) FontWeight.Bold else null) },
                { open = false; onPick(i) }, Modifier.widthIn(min = 220.dp).focusRing(RoundedCornerShape(6.dp)),
            )
        }
    }
}

@Composable
internal fun OptionsTab(
    options: List<OptionSpec>, values: Map<String, String>, waiting: Boolean, homeApp: Boolean, onHomeApp: () -> Unit,
    old: Boolean = false, onSetUp: () -> Unit = {}, onSet: (OptionSpec, String) -> Unit,
) {
    if (old) {
        Text("This game was set up before PortHub could change these. Set it up again to use them; your saves stay.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        PanelButton("Set up again", onSetUp, primary = true)
        return
    }
    FlatRows(options.map { o ->
        {
            val now = o.choice(values[o.id])
            Picker(o.name, o.choices.map { it.label }, o.choices.indexOf(now), { onSet(o, o.choices[it].value) }) { open -> SettingRow(o.name, now.label, onClick = open) }
        }
    })
    if (waiting) Text("Applies on next launch", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    if (homeApp) {
        Text("The home-screen app still starts the game with the old settings.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        PanelButton("Update the home-screen app", onHomeApp)
    }
}

/** [edited]: the mods whose options PortHub changed. */
@Composable
internal fun ModsTab(
    mods: List<Mod>, edited: Set<String>, error: String?, onSwitch: (Mod, Boolean) -> Unit, onOption: (Mod, ModOption, String) -> Unit, onRestore: (Mod) -> Unit,
    /** False when PortHub puts the mods into the game's files instead. */
    loader: Boolean = true,
) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    mods.firstOrNull { it.id == openId }?.let { m ->
        PanelDialog({ openId = null }) { ModOptions(m, m.id in edited, { o, v -> onOption(m, o, v) }, { onRestore(m) }, { openId = null }) }
    }
    Text("Installed mods", fontWeight = FontWeight.Bold)
    if (mods.isEmpty()) Text("No mods yet.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    FlatRows(mods.map { m ->
        {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                Row(
                    Modifier.fillMaxWidth().focusRing(PanelItemShape).clip(PanelItemShape).toggleable(m.on, role = Role.Switch) { onSwitch(m, it) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, fontWeight = FontWeight.Bold)
                        Text(
                            listOf(if (m.on) "Enabled" else "Disabled", m.version, m.author).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = if (m.on) MaterialTheme.colorScheme.primary else PanelColors.subtle,
                        )
                        m.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                    Switch(m.on, onCheckedChange = null)
                }
                if (m.options.isNotEmpty()) Text(
                    if (m.options.size == 1) "1 option" else "${m.options.size} options",
                    Modifier.fillMaxWidth().focusRing(PanelItemShape).clip(PanelItemShape).clickable { openId = m.id }.heightIn(min = 48.dp).wrapContentHeight(),
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                )
            }
        }
    })
    Text(
        (if (loader) "Changes apply the next time the game starts. Close it first. Many mods only make their options once the game has run with them. "
        else "Back up your saves first: a save made with mods may need them. The first time, this needs about 600 MB of free storage. ") +
            "Mods run code by their makers, so only add ones you trust.",
        style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
    )
}

@Composable
internal fun ModOptions(mod: Mod, edited: Boolean, onSet: (ModOption, String) -> Unit, onRestore: () -> Unit, onDone: () -> Unit) {
    Text(mod.name, style = MaterialTheme.typography.titleLarge)
    for (o in mod.options) key(o.path) { OptionEditor(o) { onSet(o, it) } }
    if (edited) PanelButton("Put the original options back", onRestore)
    PanelButton("Done", onDone)
}

/** A switch for true and false, and a field with a Save button for the rest. */
@Composable
internal fun OptionEditor(o: ModOption, name: String = o.name, onSet: (String) -> Unit) {
    if (o.kind == ModOption.Kind.SWITCH) Row(
        Modifier.fillMaxWidth().focusRing(PanelItemShape).clip(PanelItemShape).background(PanelColors.item)
            .toggleable(o.value.equals("true", ignoreCase = true), role = Role.Switch) { onSet(it.toString()) }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f))
        Switch(o.value.equals("true", ignoreCase = true), onCheckedChange = null)
    } else {
        var text by remember(o.value) { mutableStateOf(o.value) }
        val fits = o.parse(text) != null
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f), singleLine = true, isError = !fits, label = { Text(name) },
                supportingText = if (fits) null else ({ Text(if (o.kind == ModOption.Kind.WHOLE) "Needs a whole number" else "Needs a number") }),
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (o.kind == ModOption.Kind.TEXT) KeyboardType.Text else KeyboardType.Decimal, imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions { if (fits && text != o.value) onSet(text); defaultKeyboardAction(ImeAction.Done) },
            )
            if (text != o.value) PanelButton("Save", { onSet(text) }, Modifier.width(96.dp), primary = true, enabled = fits)
        }
    }
}

/** [can]: PortHub reaches this port's saves. [upload]: sending them to the store has been tested with it. What isn't so yet is greyed out. */
@Composable
internal fun SavesTab(store: dev.porthub.store.Store, can: Boolean, upload: Boolean, status: dev.porthub.saves.SaveStatus?, onSync: () -> Unit, onBackups: () -> Unit, onLocal: () -> Unit) {
    val later = "PortHub can't reach this port's saves yet."
    FlatRows(buildList {
        add { FlatRow("${store.label} Cloud", status?.line() ?: "Compare and sync. Manual only", later = later.takeIf { !can }, onClick = onSync) }
        if (!upload) add { FlatRow("Upload to ${store.label} Cloud", later = "Not ready for this game yet. Downloading works.".takeIf { can } ?: "Not ready for this game yet.") }
        add { FlatRow("Backup history", "What a sync replaced", later = later.takeIf { !can }, onClick = onBackups) }
        add { FlatRow("Import and export", "Saves on this device only", later = later.takeIf { !can }, onClick = onLocal) }
    })
    Text("PortHub never syncs by itself.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
}

/** The versions of a game to choose from. [waiting]: the game on the device is another one than [selected]. */
internal class VersionChoice(val labels: List<String>, val selected: Int, val waiting: Boolean, val onPick: (Int) -> Unit)

@Composable
internal fun AdvancedTab(
    builds: Boolean, installed: Boolean, cache: Long, jobs: List<JobState>, onSetUp: (() -> Unit)?, onClear: () -> Unit, onReport: () -> Unit, onSafe: (() -> Unit)? = null,
    version: VersionChoice? = null, player: VersionChoice? = null,
) {
    val busy = jobs.any { it.running }
    var asking by remember { mutableStateOf(false) }
    if (asking) PanelDialog({ asking = false }) {
        Text(if (builds) "Rebuild the game?" else "Set up again?", style = MaterialTheme.typography.titleLarge)
        Text("PortHub checks the game's files, downloads what's missing and installs the app again. Saves stay. It can take a while.")
        PanelButton(if (builds) "Rebuild" else "Set up again", { asking = false; onSetUp?.invoke() }, primary = true)
        PanelButton("Cancel", { asking = false })
    }
    val status = @Composable {
        for (j in jobs) {
            if (j.running) if (j.progress != null) LinearProgressIndicator({ j.progress }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            (j.error ?: j.message).takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = if (j.error != null) MaterialTheme.colorScheme.error else PanelColors.subtle)
            }
        }
    }
    // Above the rest, where they're seen without scrolling.
    if (busy) status()
    if (version != null && version.waiting && onSetUp != null && !busy) {
        Text("The game on this device is still the other version. Switching downloads what's different. Your saves stay, but a game saved in a newer version may not open in an older one, so finish it first.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        PanelButton("Switch to ${version.labels[version.selected]}", onSetUp, primary = true)
    }
    if (player != null && player.waiting && onSetUp != null && !busy) {
        Text("The game on this device still runs on the other one. Switching builds its app again, and may download the game first. Your saves stay.")
        PanelButton("Switch to ${player.labels[player.selected]}", onSetUp, primary = true)
    }
    FlatRows(buildList {
        if (player != null) add {
            Picker("Runs on", player.labels, player.selected, player.onPick) { open -> SettingRow("Runs on", player.labels[player.selected], !busy, onClick = open) }
        }
        if (version != null) add {
            Picker("Game version", version.labels, version.selected, version.onPick) { open ->
                SettingRow("Game version", version.labels[version.selected], !busy, onClick = open)
            }
        }
        if (installed && onSetUp != null) add { SettingRow(if (builds) "Rebuild game" else "Reinstall", "Set up again", !busy) { asking = true } }
        if (cache > 0) add { SettingRow("Clear build cache", "Free ${Formatter.formatShortFileSize(LocalContext.current, cache)}, keep saves", !busy, onClear) }
        if (onSafe != null) add { SettingRow("Safe mode", "Launch once with default settings", !busy, onSafe) }
        add { SettingRow("Report a problem", "See it first", !busy, onReport) }
    })
    if (version != null) Text(
        "A beta can have bugs and change at any time.",
        style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
    )
    if (!busy) status()
}
