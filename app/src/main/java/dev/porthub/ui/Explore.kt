package dev.porthub.ui

import android.widget.Toast
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.StepOverlay
import dev.porthub.ports.SetupLevel
import dev.porthub.store.Ownership
import kotlinx.coroutines.launch

@Composable
internal fun PageTitle(title: String, rail: Boolean, menu: () -> Unit, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(onClick = back, modifier = Modifier.focusRing()) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        else if (!rail) IconButton(onClick = menu, modifier = Modifier.focusRing()) { Icon(Icons.Outlined.Menu, "Navigation") }
        Text(title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.headlineSmall)
        actions()
    }
}

private enum class Shelf(val label: String) {
    ALL("All ports"), EASY("1-Click"), TESTED("Tested by PortHub"), UNTESTED("Not tested yet"), NEW("New"), PAD("Handheld friendly"), NATIVE("Native games"), TOUCH("Touch friendly"),
    OWNED("In library"), MORE(Ownership.ELSEWHERE), LATER("Can't be set up");

    companion object {
        /** Without a connected store PortHub doesn't know what the player owns, so it doesn't sort by it. */
        fun shown(connected: Boolean, ownFiles: Boolean) = entries.filter { connected || it != MORE && it != NEW && (ownFiles || it != OWNED) }
    }
}

/** How sure PortHub is about a port, in the words of its card. */
private fun Shown.testing() = if (row.installable.any { it.verified }) "Tested by PortHub" else "Not tested yet"

/** Ports known to work with a controller, or with touch. Most ports don't say, and aren't listed under either. */
private fun dev.porthub.ports.Recipe.padReady() = ownApp || unity != null || macos != null || godot != null || hadesAudio != null
private fun dev.porthub.ports.Recipe.touchReady() = touch || unity != null || ownTouch

@Composable
internal fun DiscoverScreen(games: List<Shown>, rail: Boolean, menu: () -> Unit, open: (String) -> Unit, add: () -> Unit, connect: () -> Unit) {
    var shelf by rememberSaveable { mutableStateOf(Shelf.ALL) }
    // The front page first; a collection, See all or a search opens the list.
    var listing by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val s = PortHubApp.services
    val connected by s.storeConnected.collectAsStateWithLifecycle()
    val sources by s.vault.sources.collectAsStateWithLifecycle()
    val shelves = Shelf.shown(connected, sources.isNotEmpty())
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val search = remember { FocusRequester() }
    val current = remember { FocusRequester() }
    val card = remember { FocusRequester() }
    val results = remember(games, shelf, query) {
        games.filter {
            (if (shelf == Shelf.LATER) it.row.unavailable != null else it.row.ports > 0) && !it.game.isPlaceholder && it.row.matches(query) &&
                when (shelf) {
                    Shelf.ALL -> true
                    Shelf.EASY -> it.row.level == SetupLevel.ONE_CLICK
                    Shelf.TESTED -> it.row.installable.any { r -> r.verified }
                    Shelf.UNTESTED -> it.row.installable.none { r -> r.verified }
                    Shelf.LATER -> true
                    // When PortHub first saw a port for a game in the library. It doesn't know this for other games.
                    Shelf.NEW -> it.game.isMine && System.currentTimeMillis() - it.added < 30L * 86_400_000
                    Shelf.PAD -> it.row.installable.any { r -> r.padReady() }
                    Shelf.NATIVE -> it.row.installable.any { r -> runsOn(r) == "Android port" }
                    Shelf.TOUCH -> it.row.installable.any { r -> r.touchReady() }
                    Shelf.OWNED -> it.game.isMine
                    Shelf.MORE -> !it.game.isMine
                }
        }.sortedWith(compareBy<Shown> { !it.game.isMine }.thenBy { it.game.name.lowercase() })
    }
    fun select(next: Shelf) {
        shelf = next
        last = null
        scope.launch { grid.scrollToItem(0) }
    }
    fun close() { searching = false; query = ""; select(shelf) }
    LaunchedEffect(shelves) { if (shelf !in shelves) shelf = Shelf.ALL }
    if (!listing) return DiscoverFront(games, connected, sources.keys, rail, menu, open, search = { listing = true; searching = true }, add, connect) { shelf = it; listing = true }
    BackHandler { if (searching) close() else listing = false }
    // A touch doesn't move the focus, so the chosen filter is scrolled to by itself.
    val chip = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(searching, shelf) {
        if (searching) search.requestFocus() else current.requestFocus()
        withFrameNanos { }
        chip.bringIntoView()
    }
    LaunchedEffect(last, results) {
        val index = results.indexOfFirst { it.game.key == last }
        if (index >= 0) {
            if (grid.layoutInfo.visibleItemsInfo.none { it.index == index }) grid.scrollToItem(index)
            withFrameNanos { }
            runCatching { card.requestFocus() }
            last = null
        }
    }
    Column(Modifier.fillMaxSize().onPreviewKeyEvent {
        when (Gamepad.button(it)) {
            Gamepad.Button.Y -> { searching = true; true }
            Gamepad.Button.L1 -> { select(shelves[(shelves.indexOf(shelf) + shelves.size - 1) % shelves.size]); true }
            Gamepad.Button.R1 -> { select(shelves[(shelves.indexOf(shelf) + 1) % shelves.size]); true }
            else -> false
        }
    }.then(if (searching) Modifier else rememberPageEntry { current })) {
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            PageTitle("Discover", rail, menu, { listing = false }) {
                Text(if (results.size == 1) "1 game" else "${results.size} games", color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = { searching = true }, modifier = Modifier.focusRing()) {
                    Icon(Icons.Outlined.Search, "Search ports")
                }
            }
            if (searching) SearchField(query, { query = it; scope.launch { grid.scrollToItem(0) } },
                search, ::close, Modifier.fillMaxWidth())
            Row(Modifier.sideScroll()) {
                shelves.forEach { item ->
                    FilterChip(selected = shelf == item, onClick = { select(item) }, label = { Text(item.label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary),
                        modifier = Modifier.then(if (shelf == item) Modifier.focusRequester(current).bringIntoViewRequester(chip) else Modifier)
                            .focusRing().padding(horizontal = 4.dp))
                }
            }
            if (results.isEmpty()) Text("No matching ports. Try another filter or search.", Modifier.padding(12.dp))
            LazyVerticalGrid(GridCells.Adaptive(if (rail) 162.dp else 128.dp), state = grid,
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 6.dp)) {
                items(results, key = { it.game.key }) { item ->
                    val game = item.game
                    Column(Modifier.then(if (last == game.key) Modifier.focusRequester(card) else Modifier)
                        .focusRing().padding(3.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface).clickable { last = game.key; open(game.key) }) {
                        Cover(game, Modifier.fillMaxWidth().aspectRatio(2.14f))
                        Column(Modifier.padding(9.dp)) {
                            Text(game.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Text(if (item.row.unavailable != null) "Can't be set up" else listOfNotNull(Ownership.label(game, connected, game.key in sources), item.testing()).joinToString(" · "),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (item.row.unavailable != null) "See why" else item.row.level?.label ?: "View details", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        HintBar(listOf("Start" to "Menu", "LB/RB" to "Filter", "Y" to "Search", "A" to "Open"))
    }
}

/** What Discover's front page leads with. */
private data class FrontRow(val title: String, val games: List<Shown>, val link: String, val all: Shelf)

/**
 * Discover's front page. Without a store it leads with adding games and ways to browse; with one, with the player's own games that
 * are ready to set up. Adding games and searching never scroll away.
 */
@Composable
private fun DiscoverFront(
    games: List<Shown>, connected: Boolean, ownFiles: Set<String>, rail: Boolean, menu: () -> Unit, open: (String) -> Unit, search: () -> Unit,
    add: () -> Unit, connect: () -> Unit, browse: (Shelf) -> Unit,
) {
    val month = System.currentTimeMillis() - 30L * 86_400_000
    val ports = remember(games) { games.filter { it.row.ports > 0 && !it.game.isPlaceholder } }
    val mine = remember(ports, ownFiles) {
        ports.filter { !it.installed && (!it.game.isUnowned || it.game.key in ownFiles) }
            .sortedWith(compareBy<Shown> { it.game.key !in ownFiles }.thenBy { it.row.level?.ordinal ?: 9 }.thenByDescending { g -> g.row.installable.any { it.verified } }.thenByDescending { it.added })
    }
    val others = remember(ports, mine) { ports.filter { !it.installed && it !in mine } }
    // The ones PortHub has tested first.
    val easy = remember(others) {
        others.filter { it.row.level == SetupLevel.ONE_CLICK }
            .sortedWith(compareByDescending<Shown> { g -> g.row.installable.any { it.verified } }.thenByDescending { it.added }.thenBy { it.game.name.lowercase() })
    }
    val more = remember(others) { others.filter { it.row.level != SetupLevel.ONE_CLICK }.sortedWith(compareBy<Shown> { it.row.level?.ordinal ?: 9 }.thenBy { it.game.name.lowercase() }) }
    val hero = easy.firstOrNull() ?: more.firstOrNull() ?: mine.firstOrNull()
    val rows = listOf(
        FrontRow("Ready to set up", mine, "In your library", Shelf.OWNED),
        FrontRow("One-click ports", easy, "See all", Shelf.EASY),
        FrontRow("More ports you can set up", more, "All ${ports.size} games", Shelf.ALL),
    )
    // The thing that was opened, so coming back lands on it instead of at the top.
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val back = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val target = last?.takeIf { l -> l == "hero" && hero != null || rows.any { r -> r.games.take(12).any { "${r.title}|${it.game.key}" == l } } }
    LaunchedEffect(ports.isEmpty()) { runCatching { (if (target != null) back else first).requestFocus() } }
    fun Modifier.returns(id: String) = if (id == target) focusRequester(back) else this
    val welcome = !connected && mine.isEmpty() && !rail
    Column(Modifier.fillMaxSize().onPreviewKeyEvent { if (Gamepad.button(it) == Gamepad.Button.Y) { search(); true } else false }.then(rememberPageEntry { if (target != null) back else first })) {
        val side = Modifier.padding(horizontal = if (rail) Dim.gutter else 16.dp)
        Box(side) {
            PageTitle("Discover", rail, menu) {
                if (!welcome) AddGamesButton(Modifier.focusRequester(first), add)
                IconButton(onClick = search, modifier = Modifier.focusRing()) { Icon(Icons.Outlined.Search, "Search ports") }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(scroll).then(side).padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
            if (welcome) Column(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(14.dp), Arrangement.spacedBy(8.dp)) {
                Text("Bring your games to Android", style = MaterialTheme.typography.titleLarge)
                Text("From a store, or from files you already have.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                StartButtons(Modifier.fillMaxWidth(), add, connect, browseLabel = "Connect a store", first = Modifier.focusRequester(first))
            }
            val ways: @Composable () -> Unit = {
                Row(Modifier.sideScroll(), Arrangement.spacedBy(8.dp)) {
                    Way(Icons.Outlined.TouchApp, "One-click") { browse(Shelf.EASY) }
                    Way(Icons.Outlined.Verified, "Tested") { browse(Shelf.TESTED) }
                    Way(Icons.Outlined.SportsEsports, "Handheld friendly") { browse(Shelf.PAD) }
                    Way(Icons.Outlined.PhoneAndroid, "Touch friendly") { browse(Shelf.TOUCH) }
                    Way(Icons.Outlined.Bolt, "Native") { browse(Shelf.NATIVE) }
                }
            }
            val row: @Composable (FrontRow) -> Unit = row@{ r ->
                val list = r.games.filter { it != hero }.take(12)
                if (list.isEmpty()) return@row
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.title, Modifier.weight(1f).padding(horizontal = 4.dp), style = SectionStyle)
                    LinkText(r.link, arrow = false) { browse(r.all) }
                }
                val width = coverWidth(rail)
                Row(Modifier.sideScroll(), Arrangement.spacedBy(8.dp)) {
                    list.forEach { g -> "${r.title}|${g.game.key}".let { id -> ShelfCover(g.game, width, true, Modifier.returns(id)) { last = id; open(g.game.key) } } }
                }
            }
            if (ports.isEmpty()) Text("No ports to show yet. Check your connection, then refresh your libraries in Settings.")
            // The player's own games come before everything else.
            if (mine.isNotEmpty()) row(rows[0])
            if (mine.isEmpty()) ways()
            if (hero != null) Featured(hero, rail, Modifier.returns("hero")) { last = "hero"; open(hero.game.key) }
            if (mine.isNotEmpty()) ways()
            rows.drop(1).forEach { row(it) }
            if (ports.isNotEmpty()) {
                // The two numbers add up to the first; games that can't be set up are counted apart.
                val tested = ports.count { g -> g.row.installable.any { it.verified } }
                val later = games.count { it.row.unavailable != null && !it.game.isPlaceholder }
                Text("All ports", Modifier.padding(start = 4.dp, top = 8.dp), style = SectionStyle)
                Text("PortHub can set up ${ports.size} games: $tested tested by PortHub and ${ports.size - tested} not tested yet.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinkText("All ${ports.size}") { browse(Shelf.ALL) }
                    LinkText("$tested tested") { browse(Shelf.TESTED) }
                    LinkText("${ports.size - tested} not tested") { browse(Shelf.UNTESTED) }
                    if (later > 0) LinkText("$later more can't be set up yet") { browse(Shelf.LATER) }
                }
            }
        }
        HintBar(listOf("Start" to "Menu", "Y" to "Search", "A" to "Open"))
    }
}

/** One port worth a look: small art with its name beside it. */
@Composable
private fun Featured(hero: Shown, rail: Boolean, modifier: Modifier, open: () -> Unit) = Row(
    modifier.fillMaxWidth().focusRing(Corner).clip(Corner).background(PanelColors.panel).clickable(onClickLabel = "Explore port", onClick = open).padding(10.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    StoreArt(hero.game, (if (rail) Modifier.width(190.dp) else Modifier.weight(0.46f)).aspectRatio(616f / 353f).clip(Corner))
    Column(Modifier.weight(if (rail) 1f else 0.54f), Arrangement.spacedBy(3.dp)) {
        Text("Worth a look", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(hero.game.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(hero.row.level?.label, hero.testing()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        Text("Explore port", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
    }
}

/** A way to browse: an icon and a name. */
@Composable
private fun Way(icon: ImageVector, label: String, onClick: () -> Unit) = Row(
    Modifier.focusRing(Corner).clip(Corner).background(PanelColors.panel).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).heightIn(min = Dim.touch).padding(horizontal = 14.dp),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) {
    Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

/** The Ko-fi page's address. Empty until there is one. */
private val support get() = dev.porthub.BuildConfig.SUPPORT_URL

internal enum class SettingsPage(val title: String) {
    MAIN("Settings"), DEVICE("Your device"), SOURCES("Game sources"), SYSTEM("System files and keys"), LIBRARY("Appearance & library"), CONTROLS("Controller & touch"), COMPATIBILITY("Device compatibility"), STORAGE("Storage & downloads"),
    UPDATES("Updates & release channel"), SUPPORT("Support PortHub"), ABOUT("About & diagnostics")
}

@Composable
internal fun SettingsScreen(rail: Boolean, menu: () -> Unit, back: () -> Unit, accounts: () -> Unit, add: () -> Unit, start: SettingsPage = SettingsPage.MAIN, open: (String) -> Unit = {}) {
    var page by rememberSaveable { mutableStateOf(start) }
    var last by rememberSaveable { mutableStateOf(SettingsPage.DEVICE) }
    val entry = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val sub = rememberScrollState()
    fun leave() { if (page == SettingsPage.MAIN) back() else page = SettingsPage.MAIN }
    BackHandler(page != SettingsPage.MAIN) { page = SettingsPage.MAIN }
    LaunchedEffect(page) { if (page == SettingsPage.MAIN) runCatching { entry.requestFocus() } else sub.scrollTo(0) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).padding(horizontal = if (rail) Dim.gutter else 16.dp)) {
            PageTitle(page.title, rail, menu, ::leave)
            Column(
                Modifier.widthIn(max = Dim.column).fillMaxWidth().verticalScroll(if (page == SettingsPage.MAIN) scroll else sub).padding(bottom = 16.dp),
                Arrangement.spacedBy(if (page == SettingsPage.MAIN) 4.dp else 10.dp),
            ) {
                when (page) {
                    SettingsPage.MAIN -> SettingsList(accounts, { if (it == last) Modifier.focusRequester(entry) else Modifier }) { last = it; page = it }
                    SettingsPage.DEVICE -> DevicePage()
                    SettingsPage.SOURCES -> GameSources(add)
                    SettingsPage.SYSTEM -> { SystemFilesCard(); SwitchKeysCard() }
                    SettingsPage.LIBRARY -> LibrarySettings()
                    SettingsPage.CONTROLS -> GlobalTouchSetting()
                    SettingsPage.COMPATIBILITY -> { CompatibilityPage(); StepsSwitch() }
                    SettingsPage.STORAGE -> {
                        DownloadRules()
                        StorageCard()
                        StorageList(open)
                    }
                    SettingsPage.UPDATES -> {
                        UpdatesCard()
                        val channel = if (PortHubApp.services.updater.preview) "Supporter Preview" else "Stable"
                        if (support.isEmpty()) FlatRow("Release channel", later = if (channel == "Stable") "Stable. Preview versions aren't ready yet" else channel)
                        else FlatRow("Release channel", channel) { page = SettingsPage.SUPPORT }
                    }
                    SettingsPage.SUPPORT -> SupportPage(support) { page = SettingsPage.UPDATES }
                    SettingsPage.ABOUT -> {
                        val uri = androidx.compose.ui.platform.LocalUriHandler.current
                        FlatRow("PortHub ${PortHubApp.services.updater.currentVersion}", "Free and open source, GPL-3.0")
                        FlatRow("Source code and credits", "On GitHub") { uri.openUri("https://github.com/PepePondo/PortHub") }
                        ReportRows()
                        LogRow()
                        LastCrashReportCard()
                    }
                }
            }
        }
        HintBar(listOf("Start" to "Menu", "A" to "Select", "B" to "Back"))
    }
}

@Composable
private fun SettingsList(accounts: () -> Unit, focus: (SettingsPage) -> Modifier, go: (SettingsPage) -> Unit) {
    val purple = MaterialTheme.colorScheme.primary
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = PortHubApp.services
    var exportingEsde by remember { mutableStateOf(false) }
    var exportingIisu by remember { mutableStateOf(false) }
    var iisuBusy by remember { mutableStateOf(false) }
    var drivers by remember { mutableStateOf(false) }
    if (drivers) DriverLibrary { drivers = false }
    Column(
        focus(SettingsPage.DEVICE).fillMaxWidth().focusRing(Corner).clip(Corner).background(PanelColors.panel).clickable { go(SettingsPage.DEVICE) }.padding(14.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.PhoneAndroid, null, Modifier.size(26.dp), tint = purple)
            Column(Modifier.weight(1f)) {
                Text("Your device", fontWeight = FontWeight.Bold)
                Text(deviceLine(), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            }
            Icon(Icons.Outlined.ChevronRight, null)
        }
        Text("View hardware and compatibility report", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    }
    @Composable fun line() = HorizontalDivider(Modifier.padding(vertical = 6.dp), color = PanelColors.item)
    @Composable fun label(text: String) = GroupLabel(text, Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp))
    label("Personalisation")
    IconRow(Icons.Outlined.GridView, "Appearance & library", "Layout, sorting and which games show", focus(SettingsPage.LIBRARY), purple) { go(SettingsPage.LIBRARY) }
    IconRow(Icons.Outlined.SportsEsports, "Controller & touch", "One layout for every game", focus(SettingsPage.CONTROLS), purple) { go(SettingsPage.CONTROLS) }
    line()
    label("Game management")
    IconRow(Icons.Outlined.People, "Accounts", "Steam, GOG and Epic", tint = purple, onClick = accounts)
    IconRow(Icons.Outlined.FolderOpen, "Game sources", "Your own PC and console files", focus(SettingsPage.SOURCES), purple) { go(SettingsPage.SOURCES) }
    IconRow(Icons.Outlined.VpnKey, "System files and keys", "For the few console ports that need them", focus(SettingsPage.SYSTEM), purple) { go(SettingsPage.SYSTEM) }
    IconRow(Icons.Outlined.Memory, "Device compatibility", "Warnings and help during setup", focus(SettingsPage.COMPATIBILITY), purple) { go(SettingsPage.COMPATIBILITY) }
    IconRow(Icons.Outlined.Layers, "Graphics drivers", driverLine(drivers), tint = purple) { drivers = true }
    IconRow(Icons.Outlined.Storage, "Storage & downloads", "What takes space, and where downloads go", focus(SettingsPage.STORAGE), purple) { go(SettingsPage.STORAGE) }
    IconRow(
        Icons.AutoMirrored.Outlined.OpenInNew, "Export for ES-DE",
        if (exportingEsde) "Choose a folder in the dialog" else "Create .app shortcuts for installed games",
        tint = purple, later = if (exportingEsde) "Exporting…" else null,
    ) {
        if (!exportingEsde) {
            exportingEsde = true
            scope.launch {
                try {
                    val message = s.actions.exportEsde()
                    if (message != "Export cancelled") Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(ctx, e.message ?: "Couldn't export shortcuts", Toast.LENGTH_LONG).show()
                } finally {
                    exportingEsde = false
                }
            }
        }
    }
    IconRow(
        Icons.Outlined.SportsEsports, "Export icons for iiSU",
        if (exportingIisu) "Copying icons…" else "Copy app icons to iiSU's media folder",
        tint = purple, later = if (exportingIisu) "Exporting…" else null,
    ) {
        if (!exportingIisu) {
            exportingIisu = true
            scope.launch {
                try {
                    val message = s.actions.exportIisu()
                    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(ctx, e.message ?: "Couldn't export icons for iiSU", Toast.LENGTH_LONG).show()
                } finally {
                    exportingIisu = false
                }
            }
        }
    }
    IconRow(
        Icons.Outlined.SportsEsports, "Export .steam shortcuts for iiSU",
        if (iisuBusy) "Working…" else "Write a .steam file for each installed game",
        tint = purple, later = if (iisuBusy) "Working…" else null,
    ) {
        if (!iisuBusy) {
            iisuBusy = true
            scope.launch {
                try {
                    val message = s.actions.exportIisuSteam()
                    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(ctx, e.message ?: "Couldn't export .steam shortcuts", Toast.LENGTH_LONG).show()
                } finally { iisuBusy = false }
            }
        }
    }
    IconRow(
        Icons.Outlined.SportsEsports, "Set up PortHub in iiSU",
        "Add PortHub as an emulator for Steam shortcuts",
        tint = purple, later = if (iisuBusy) "Working…" else null,
    ) {
        if (!iisuBusy) {
            iisuBusy = true
            scope.launch {
                try {
                    val message = s.actions.configureIisu()
                    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(ctx, e.message ?: "Couldn't update iiSU", Toast.LENGTH_LONG).show()
                } finally { iisuBusy = false }
            }
        }
    }
    IconRow(Icons.Outlined.Cloud, "Save management", "", tint = purple, later = "One place for every game isn't ready yet. Use the cloud on a game's page") {}
    line()
    label("PortHub")
    if (support.isEmpty()) IconRow(Icons.Outlined.FavoriteBorder, "Support PortHub", "", tint = purple, later = "Not ready yet") {}
    else IconRow(Icons.Outlined.FavoriteBorder, "Support PortHub", "Help fund it, and get early builds", focus(SettingsPage.SUPPORT), purple) { go(SettingsPage.SUPPORT) }
    IconRow(Icons.Outlined.Inventory2, "Updates & release channel", "Version ${PortHubApp.services.updater.currentVersion}", focus(SettingsPage.UPDATES), purple) { go(SettingsPage.UPDATES) }
    IconRow(Icons.Outlined.Info, "About & diagnostics", "Version, reports and credits", focus(SettingsPage.ABOUT), purple) { go(SettingsPage.ABOUT) }
}

@Composable
private fun LibrarySettings() {
    val s = PortHubApp.services
    val context = LocalContext.current
    var view by LibraryFilters.view
    var sort by LibraryFilters.sort
    var blur by LibraryFilters.blur
    val unowned by s.showUnowned.collectAsStateWithLifecycle()
    val loading by s.libraryLoading.collectAsStateWithLifecycle()
    FlatRow("Theme", later = "Dark. Other themes aren't ready yet")
    Choice(Icons.Outlined.GridView, "Layout", view, LibView.entries, { it.label }) { view = it; LibraryFilters.save(context) }
    Choice(Icons.Outlined.Sort, "Sort by", sort, LibSort.entries, { it.label }) { sort = it; LibraryFilters.save(context) }
    Setting(Icons.Outlined.BlurOn, "Blur behind box art", { blur = !blur; LibraryFilters.save(context) }) { Switch(blur, onCheckedChange = null) }
    Setting(Icons.Outlined.Explore, "Include games outside your libraries", { s.setShowUnowned(!unowned) }) { Switch(unowned, onCheckedChange = null) }
    Setting(Icons.Outlined.Refresh, if (loading) "Refreshing libraries…" else "Refresh libraries", { if (!loading) s.refreshAll() }) {
        if (loading) CircularProgressIndicator(Modifier.size(22.dp))
    }
}

@Composable
private fun StepsSwitch() {
    val context = LocalContext.current
    var guidance by remember { mutableStateOf(StepOverlay.enabled(context)) }
    Setting(Icons.Outlined.TipsAndUpdates, "Show steps over other apps", { guidance = !guidance; StepOverlay.setEnabled(context, guidance) }) { Switch(guidance, onCheckedChange = null) }
    if (guidance && !StepOverlay.canShow(context)) Text(
        "Android requires permission to display setup steps over a game. Grant it during setup.",
        Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
    )
}

@Composable
private fun Setting(icon: ImageVector, label: String, click: () -> Unit, modifier: Modifier = Modifier, end: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().focusRing().padding(3.dp).clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.surface).clickable(onClick = click)
        .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp))
        Text(label, Modifier.weight(1f))
        end()
    }
}

@Composable
internal fun <T> Choice(icon: ImageVector, label: String, current: T, values: List<T>, title: (T) -> String,
    modifier: Modifier = Modifier, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Setting(icon, label, { expanded = true }, modifier) {
            Text(title(current), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Outlined.ExpandMore, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            values.forEach { item ->
                DropdownMenuItem(modifier = Modifier.focusTint(), text = { Text(title(item)) }, onClick = { select(item); expanded = false },
                    trailingIcon = { if (item == current) Icon(Icons.Outlined.Check, null) })
            }
        }
    }
}
