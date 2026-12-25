package dev.porthub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.device.Fit
import dev.porthub.ports.Recipe
import dev.porthub.ports.SetupLevel
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.vault.ImportState
import dev.porthub.vault.LocalCheck
import dev.porthub.vault.LocalMatch
import dev.porthub.vault.LocalSource
import dev.porthub.vault.OriginalState
import dev.porthub.vault.Wanted
import kotlinx.coroutines.launch

/** Where another page sends the hub next; it takes this once. */
internal object HubGo {
    enum class To { DISCOVER, SYSTEM_FILES, STORAGE }

    val next = mutableStateOf<To?>(null)
}

private val RouteShape = RoundedCornerShape(16.dp)

/**
 * One way in: an icon, its name, a line below and an arrow. [tags]: what it covers, as small labels. [tall]: the icon goes on top, for
 * cards side by side. [primary]: the one most players want.
 */
@Composable
internal fun RouteCard(
    icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, focus: Modifier = Modifier, tall: Boolean = false, color: Color = PanelColors.panel,
    tags: List<String> = emptyList(), primary: Boolean = false, onClick: () -> Unit,
) {
    val ink = if (primary) MaterialTheme.colorScheme.onPrimary else Color.White
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (primary) ink.copy(alpha = 0.85f) else PanelColors.subtle)
            if (tags.isNotEmpty()) FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(6.dp)) {
                for (tag in tags) Text(tag, Modifier.background(PanelColors.item, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1)
            }
        }
    }
    val base = modifier.then(focus).focusRing(RouteShape).clip(RouteShape).background(if (primary) MaterialTheme.colorScheme.primary else color)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 12.dp)
    if (tall) Column(base, Arrangement.spacedBy(12.dp)) {
        // The arrow stays: a big card with only words doesn't look like something to press.
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { IconTile(icon, primary); Icon(Icons.Outlined.ChevronRight, null, tint = ink) }
        words(Modifier.fillMaxWidth())
    } else Row(base, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        IconTile(icon, primary)
        words(Modifier.weight(1f))
        Icon(Icons.Outlined.ChevronRight, null, tint = ink)
    }
}

@Composable
internal fun IconTile(icon: ImageVector, primary: Boolean = false) = Box(Modifier.size(44.dp).background(if (primary) Color.Transparent else IconBack, Corner), Alignment.Center) {
    Icon(icon, null, Modifier.size(26.dp), tint = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
}

private val IconBack = Color(0xFF2A2036)

/** Something good to know, in blue: never a warning. [action]: what the player can do about it. */
@Composable
internal fun InfoPanel(title: String, text: String?, modifier: Modifier = Modifier, icon: ImageVector = Icons.Outlined.VerifiedUser, action: Pair<String, () -> Unit>? = null) = Row(
    modifier.fillMaxWidth().background(PanelColors.notice, Corner).padding(14.dp), Arrangement.spacedBy(12.dp),
) {
    Icon(icon, null, Modifier.size(22.dp), tint = PanelColors.noticeLine)
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, color = PanelColors.noticeInk)
        text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.75f)) }
        action?.let { (label, go) -> OutlinedButton(go, Modifier.focusRing(RoundedCornerShape(24.dp))) { Text(label, color = Color.White) } }
    }
}

/** The button that leads to [AddGamesScreen], the same on every page. */
@Composable
internal fun AddGamesButton(modifier: Modifier = Modifier, onClick: () -> Unit) = Button(
    onClick, modifier.focusRing(RoundedCornerShape(12.dp)).padding(2.dp), shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(start = 10.dp, end = 14.dp),
) {
    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
    Text("Add games", Modifier.padding(start = 6.dp), maxLines = 1, fontWeight = FontWeight.SemiBold)
}

/** The two things to do when there's nothing here yet. */
@Composable
internal fun StartButtons(modifier: Modifier, add: () -> Unit, browse: () -> Unit, addLabel: String = "Add games", browseLabel: String = "Browse ports", first: Modifier = Modifier) = Row(modifier, Arrangement.spacedBy(8.dp)) {
    PrimaryButton(addLabel, first.weight(1f), icon = Icons.Outlined.Add, onClick = add)
    OutlinedButton(
        browse, Modifier.weight(1f).heightIn(min = Dim.primary).focusRing(RoundedCornerShape(14.dp)).padding(4.dp), shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) { Text(browseLabel, textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = FontWeight.SemiBold) }
}

/** A page of its own, beside the hub. */
@Composable
private fun AddPage(
    title: String, back: () -> Unit, first: FocusRequester = remember { FocusRequester() }, hints: List<Pair<String, String>> = listOf("A" to "Select", "B" to "Back"),
    keys: (Gamepad.Button) -> Boolean = { false }, content: @Composable ColumnScope.(wide: Boolean, first: FocusRequester) -> Unit,
) = Surface(color = MaterialTheme.colorScheme.background) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.TopCenter) {
        val wide = maxWidth >= 600.dp && maxWidth > maxHeight
        Column(Modifier.fillMaxSize().onPreviewKeyEvent { e -> Gamepad.button(e)?.let(keys) == true }.then(rememberPageEntry { first })) {
            Column(Modifier.widthIn(max = 1100.dp).fillMaxWidth().weight(1f).align(Alignment.CenterHorizontally).padding(horizontal = if (wide) Dim.gutter else 16.dp)) {
                PageTitle(title, false, {}, back)
                content(wide, first)
            }
            HintBar(hints)
        }
    }
}

/**
 * A page that fills an upright screen: [top] is to read, [bottom] is to press and sits where a thumb reaches, and [middle] is between them
 * with the free room shared out around it. Sideways the page is low anyway, so they follow each other. All of it scrolls when it doesn't fit, as with large text.
 */
@Composable
internal fun ColumnScope.Reach(wide: Boolean, top: @Composable ColumnScope.() -> Unit, middle: (@Composable ColumnScope.() -> Unit)? = null, bottom: @Composable ColumnScope.() -> Unit) = BoxWithConstraints(Modifier.weight(1f).widthIn(max = 1100.dp)) {
    val room = maxHeight
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = if (wide) 0.dp else room).padding(top = 4.dp, bottom = 12.dp), if (wide) Arrangement.spacedBy(12.dp) else Arrangement.SpaceBetween) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = top)
        middle?.let { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = it) }
        Column(Modifier.padding(top = if (wide) 0.dp else 12.dp), Arrangement.spacedBy(12.dp), content = bottom)
    }
}

/** What a page is for, over its choices: with PortHub's mark on a card of its own when there's room. */
@Composable
private fun Lead(title: String, text: String, wide: Boolean) {
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        }
    }
    if (wide) return words(Modifier.padding(horizontal = 4.dp))
    Row(Modifier.fillMaxWidth().background(PanelColors.panel, RouteShape).padding(horizontal = 16.dp, vertical = 18.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        words(Modifier.weight(1f))
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(dev.porthub.R.drawable.porthub_mark), null, Modifier.width(84.dp).aspectRatio(1.6f))
    }
}

/** A promise in one line. */
@Composable
internal fun Promise(text: String) = Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Icon(Icons.Outlined.VerifiedUser, null, Modifier.size(18.dp), tint = PanelColors.noticeLine)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = PanelColors.noticeInk)
}

@Composable
private fun Line() = HorizontalDivider(color = PanelColors.item)

/** Where are your games? Three ways in, none better than the others, and none needs an account but the first. */
@Composable
internal fun AddGamesScreen(back: () -> Unit, stores: () -> Unit, files: () -> Unit, console: () -> Unit, browse: () -> Unit) = AddPage("Add games", back) { wide, first ->
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Upright, all of it sits together and low, in reach of a thumb.
    Reach(wide, top = {}, middle = {
        Lead("Where are your games?", "Choose a source to get started.", wide)
        AddRoutes(wide, first, stores, files, console)
    }) {
        Promise("No account is required to import your own files.")
        Line()
        LinkText("Browse supported games instead", Modifier.align(Alignment.CenterHorizontally), arrow = false, color = MaterialTheme.colorScheme.primary, onClick = browse)
    }
}

/** The three ways to add games, side by side when there's room: a store's library, and files the player has. */
@Composable
internal fun AddRoutes(wide: Boolean, first: FocusRequester, stores: () -> Unit, files: () -> Unit, console: () -> Unit) {
    val online = "Online libraries"
    val local = "Local game files"
    val store: @Composable (Modifier) -> Unit =
        { RouteCard(Icons.Outlined.Storefront, "Connect a storefront", "Find ports for games in your online library.", it, Modifier.focusRequester(first), wide, tags = listOf("Steam", "GOG", "Epic"), onClick = stores) }
    val own = listOf<@Composable (Modifier) -> Unit>(
        { RouteCard(Icons.Outlined.FolderOpen, "Import PC games", "Use game folders or ZIP files already on your device.", it, tall = wide, onClick = files) },
        { RouteCard(Icons.Outlined.SportsEsports, "Import console games", "Use your existing console game backups.", it, tall = wide, onClick = console) },
    )
    if (wide) Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(8.dp)) { GroupLabel(online, Modifier.padding(start = 4.dp)); store(Modifier.fillMaxWidth().weight(1f)) }
        Column(Modifier.weight(2f).fillMaxHeight(), Arrangement.spacedBy(8.dp)) {
            GroupLabel(local, Modifier.padding(start = 4.dp))
            Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) { own.forEach { it(Modifier.weight(1f).fillMaxHeight()) } }
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GroupLabel(online, Modifier.padding(start = 4.dp))
        store(Modifier.fillMaxWidth().heightIn(min = 104.dp))
        GroupLabel(local, Modifier.padding(start = 4.dp, top = 6.dp))
        own.forEach { it(Modifier.fillMaxWidth().heightIn(min = 88.dp)) }
    }
}

/** The games that can be set up from the player's own files, each with the port that does it. */
@Composable
internal fun importable(): List<Wanted> {
    val s = PortHubApp.services
    val library by s.library.collectAsStateWithLifecycle()
    val copies by s.copies.collectAsStateWithLifecycle()
    val others by s.discover.collectAsStateWithLifecycle()
    return remember(library, copies, others) {
        val spare = copies.values.distinct().flatMap { keys -> keys - s.pickCopy(keys) { true } }.toSet()
        (library.filter { it.store != Store.BACKUP && it.key !in spare } + others).mapNotNull { g ->
            s.recipes.forGame(g).filter(LocalCheck::supports).let { all -> all.firstOrNull { it.verified } ?: all.firstOrNull() }?.let { Wanted(g, it) }
        }.sortedBy { it.game.name.lowercase() }
    }
}

/** PC games from the player's own files: files first, and PortHub says which game it is, or the game first. Both end at [FileCheckScreen]. */
@Composable
internal fun ImportFilesScreen(back: () -> Unit, list: () -> Unit) = AddPage("Import PC games", back) { wide, first ->
    val imports = PortHubApp.services.imports
    val games = importable()
    var asking by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Reach(wide, top = {}, middle = {
        Lead("Let's find your game", "Use an existing copy of a supported PC game.", wide)
        val cards = listOf<@Composable (Modifier) -> Unit>(
            { RouteCard(Icons.Outlined.FolderOpen, "Find games on this device", "Select a folder or ZIP archive.", it, Modifier.focusRequester(first), tall = !wide, primary = true) { asking = true } },
            { RouteCard(Icons.Outlined.Search, "Choose a supported game", "Find out which files you'll need.", it, tall = !wide, onClick = list) },
        )
        if (wide) Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) { cards.forEach { it(Modifier.weight(1f).fillMaxHeight()) } }
        else cards.forEach { it(Modifier.fillMaxWidth()) }
    }) {
        Line()
        IconRow(Icons.Outlined.Computer, "Games still on your computer?", "Learn how to transfer them.", tint = MaterialTheme.colorScheme.primary) { guide = true }
        Promise("Your original files stay unchanged.")
    }
    // Out of the way of PortHub's own browser, or it would cover it once the device turns; back again if the player leaves that.
    val browse by imports.browse.collectAsStateWithLifecycle()
    if (asking && browse == null) ChooseFilesSheet(null, { zip, keys -> imports.pick(zip, keys, null, games.map { g -> g.game }) }, { asking = false; guide = true }) { asking = false }
    if (guide) TransferSheet({ guide = false; asking = true }) { guide = false }
}

private enum class Pick(val label: String) { EASY("1-Click"), TESTED("Tested"), FITS("Suits this device") }

/** The version of the game to have, whatever computer it's for. */
private fun Recipe.files() = "${platform.label} files"

/**
 * The games PortHub can set up from files. A row opens the game's page; with room for two panes it shows what the game needs beside the
 * list. While files wait for their game, a row says that they're of that one.
 */
@Composable
internal fun SupportedGamesScreen(back: () -> Unit, open: (String) -> Unit) {
    val s = PortHubApp.services
    val keys = byKeys()
    val games = importable()
    val state by s.imports.state.collectAsStateWithLifecycle()
    val waiting = (state as? ImportState.Checked)?.source
    val profile by s.device.profile.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    /** The filters that are on. A game has to pass all of them. */
    var picks by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    fun turn(p: Pick) { picks = ArrayList(if (p.name in picks) picks - p.name else picks + p.name) }
    var backwards by rememberSaveable { mutableStateOf(false) }
    var at by rememberSaveable { mutableStateOf<String?>(null) }
    var needs by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(false) }
    val fits = remember(games, profile) { games.associate { it.game.key to s.device.check(it.recipe).fit } }
    val shown = remember(games, fits, query, picks, backwards) {
        games.filter { g ->
            g.game.name.contains(query.trim(), ignoreCase = true) && picks.all { p ->
                when (Pick.valueOf(p)) {
                    Pick.EASY -> SetupLevel.of(g.recipe) == SetupLevel.ONE_CLICK
                    Pick.TESTED -> g.recipe.verified
                    Pick.FITS -> fits[g.game.key].let { it == Fit.TESTED || it == Fit.MEETS }
                }
            }
        }.let { if (backwards) it.reversed() else it }
    }
    val rows = rememberLazyListState()
    val search = remember { FocusRequester() }
    val row = remember { FocusRequester() }
    val pane = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val target = shown.firstOrNull { it.game.key == at } ?: shown.firstOrNull()
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { row.requestFocus() } }
    AddPage(if (waiting != null) "Which game is it?" else "Supported PC games", back, row, listOf("Y" to "Search", "A" to "Select", "B" to "Back"), { if (it == Gamepad.Button.Y) { runCatching { search.requestFocus() }; true } else false }) { _, _ ->
        BoxWithConstraints(Modifier.weight(1f)) {
            val two = waiting == null && maxWidth >= 640.dp && maxWidth > maxHeight
            val short = maxHeight < 480.dp
            val list: @Composable (Modifier) -> Unit = { m ->
                Column(m, Arrangement.spacedBy(6.dp)) {
                    if (waiting != null) Text("Pick the game \"${waiting.name}\" holds. PortHub then checks its files.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    SearchField(query, { query = it; rows.requestScrollToItem(0) }, search, { query = "" }, Modifier.fillMaxWidth(), stays = true)
                    // The rest are in the menu, so no label is ever cut off beside the details.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val top = { rows.requestScrollToItem(0) }
                        val colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = MaterialTheme.colorScheme.onPrimary, selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                        )
                        listOf(Pick.EASY, Pick.TESTED).forEach { p ->
                            FilterChip(p.name in picks, { turn(p); top() }, { Text(p.label, maxLines = 1) }, Modifier.focusRing(RoundedCornerShape(8.dp)), colors = colors)
                        }
                        Box {
                            FilterChip(
                                Pick.FITS.name in picks, { menu = true }, { Text(if (picks.isEmpty()) "Filters" else "Filters (${picks.size})", maxLines = 1) }, Modifier.focusRing(RoundedCornerShape(8.dp)),
                                leadingIcon = { Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp)) }, colors = colors,
                            )
                            DropdownMenu(menu, { menu = false }) {
                                Pick.entries.forEach { p ->
                                    DropdownMenuItem({ Text(p.label) }, { turn(p); top() }, Modifier.focusTint(), trailingIcon = { Checkbox(p.name in picks, null) })
                                }
                                HorizontalDivider()
                                DropdownMenuItem({ Text("Show all games") }, { picks = arrayListOf(); menu = false; top() }, Modifier.focusTint(), enabled = picks.isNotEmpty())
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (shown.size == 1) "1 game" else "${shown.size} games", Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                        TextButton({ backwards = !backwards; rows.requestScrollToItem(0) }, Modifier.focusRing(RoundedCornerShape(20.dp))) {
                            Text(if (backwards) "Z–A" else "A–Z", color = Color.White)
                            Icon(if (backwards) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward, "Turn the order around", Modifier.padding(start = 4.dp).size(16.dp), tint = Color.White)
                        }
                    }
                    if (shown.isEmpty()) Text(
                        if (query.isBlank()) "No games match these filters." else "No supported game is called that. Check the spelling, or try another filter.",
                        Modifier.padding(8.dp), color = PanelColors.subtle,
                    )
                    LazyColumn(Modifier.weight(1f), rows, PaddingValues(vertical = 4.dp)) {
                        items(shown, key = { it.game.key }) { g ->
                            GameRow(
                                g, fits[g.game.key] ?: Fit.UNKNOWN, two && g == target, (if (g == target) Modifier.focusRequester(row) else Modifier).then(if (two) Modifier.onFocusChanged { if (it.isFocused) at = g.game.key } else Modifier),
                            ) {
                                at = g.game.key
                                when {
                                    waiting != null -> s.imports.check(waiting, g, emptyList())
                                    two -> runCatching { pane.requestFocus() }
                                    else -> open(g.game.key)
                                }
                            }
                        }
                    }
                }
            }
            if (!two) list(Modifier.fillMaxSize())
            else Row(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp)) {
                list(Modifier.weight(0.45f).fillMaxHeight())
                VerticalDivider(Modifier.padding(bottom = 12.dp), color = PanelColors.line)
                target?.let { g ->
                    Pane(g, fits[g.game.key] ?: Fit.UNKNOWN, short, needs, { needs = !needs }, pane, { zip -> s.imports.pick(zip, keys(), g, emptyList()) }, { open(g.game.key) }, { guide = true }, Modifier.weight(0.55f).fillMaxHeight())
                }
            }
        }
    }
    if (guide) TransferSheet(null) { guide = false }
}

/**
 * A game of the list: small art, its name, which version it takes, and how it's set up or why it may not work here. [chosen]: its details
 * are beside the list, which only shades the row a little, since nothing is decided by it.
 */
@Composable
private fun GameRow(g: Wanted, fit: Fit, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) = Column {
    Row(
        modifier.fillMaxWidth().focusRing(Corner).clip(Corner).background(if (chosen) PanelColors.panel else Color.Transparent).clickable(role = Role.Button, onClick = onClick).padding(8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        StoreArt(g.game, Modifier.width(92.dp).aspectRatio(616f / 353f).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f)) {
            Text(g.game.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(g.recipe.files(), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            if (fit == Fit.LIMITED || fit == Fit.BLOCKED) Text(fit.label, style = MaterialTheme.typography.bodyMedium, color = fit.color())
            else SetupLevel.of(g.recipe)?.let { Text(it.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = PanelColors.subtle)
    }
    HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = PanelColors.item)
}

/** Beside the list: the game, and its files one press away. */
@Composable
private fun Pane(
    g: Wanted, fit: Fit, short: Boolean, needs: Boolean, toggle: () -> Unit, first: FocusRequester, choose: (Boolean) -> Unit, page: () -> Unit, transfer: () -> Unit, modifier: Modifier,
) = Column(modifier.verticalScroll(remember(g.game.key) { androidx.compose.foundation.ScrollState(0) }).padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
    // On a low screen the buttons matter more than the picture.
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(2.dp)) {
            Text(g.game.name, style = MaterialTheme.typography.titleLarge)
            Text(listOfNotNull("${g.recipe.platform.label} version", SetupLevel.of(g.recipe)?.label).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            FitLine(fit)
        }
    }
    if (short) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        StoreArt(g.game, Modifier.weight(0.45f).aspectRatio(616f / 353f).clip(Corner))
        words(Modifier.weight(0.55f))
    } else {
        StoreArt(g.game, Modifier.fillMaxWidth().aspectRatio(616f / 353f).clip(Corner))
        words(Modifier.fillMaxWidth())
    }
    // What to have comes before the buttons that ask for it.
    Column(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.spacedBy(2.dp)) {
        Text("What you'll need", style = MaterialTheme.typography.titleMedium)
        Text("The complete ${g.recipe.platform.label} game folder, or a ZIP of it", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        if (needs) { Spacer(Modifier.height(4.dp)); FileRows(LocalCheck.files(g.recipe)) }
        LinkText(if (needs) "Hide required files" else "View required files", Modifier.offset(x = (-8).dp), arrow = false, color = MaterialTheme.colorScheme.primary, onClick = toggle)
    }
    if (fit == Fit.BLOCKED) PrimaryButton("See why it won't run", Modifier.focusRequester(first), onClick = page)
    else if (short) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton("Choose folder", Modifier.weight(1f).focusRequester(first), icon = Icons.Outlined.FolderOpen) { choose(false) }
        SecondaryButton("Choose ZIP", Modifier.weight(1f)) { choose(true) }
    } else {
        PrimaryButton("Choose folder", Modifier.focusRequester(first), icon = Icons.Outlined.FolderOpen) { choose(false) }
        SecondaryButton("Choose ZIP") { choose(true) }
    }
    IconRow(Icons.Outlined.Computer, "Transfer from PC", null, tint = MaterialTheme.colorScheme.primary, onClick = transfer)
    if (fit != Fit.BLOCKED) IconRow(Icons.Outlined.Info, "Open game page", null, tint = MaterialTheme.colorScheme.primary, onClick = page)
}

/** How the port fits this device: never about the files. */
@Composable
private fun FitLine(fit: Fit) = Row(Modifier.padding(top = 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    Icon(if (fit == Fit.LIMITED || fit == Fit.BLOCKED) Icons.Outlined.WarningAmber else Icons.Outlined.PhoneAndroid, null, Modifier.size(16.dp), tint = fit.color())
    Text(fit.label, style = MaterialTheme.typography.bodyMedium, color = fit.color())
}

/** What a copy of the game must hold, one row for each file or folder PortHub knows it by. */
@Composable
internal fun RequiredFiles(recipe: Recipe, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().background(PanelColors.item, Corner).padding(14.dp), Arrangement.spacedBy(6.dp)) {
    Text("Required files", style = MaterialTheme.typography.titleMedium)
    Text("The complete ${recipe.platform.label} game files, including:", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    FileRows(LocalCheck.files(recipe))
}

@Composable
private fun FileRows(names: List<String>, tint: Color = PanelColors.subtle) = names.forEach { name ->
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if ('.' in name) Icons.AutoMirrored.Outlined.InsertDriveFile else Icons.Outlined.Folder, if ('.' in name) "File" else "Folder", Modifier.size(18.dp), tint = tint)
        Text(name, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A folder or a ZIP? For [wanted], or for whatever game is in it. [choose] gets true for a ZIP. */
@Composable
internal fun ChooseFilesSheet(wanted: Wanted?, choose: (zip: Boolean, keys: Boolean) -> Unit, transfer: () -> Unit, cancel: () -> Unit) = PanelDialog(cancel, bottom = true) {
    val first = remember { FocusRequester() }
    FocusFirst(first)
    if (wanted == null) Text("Choose game files", style = MaterialTheme.typography.titleLarge)
    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        StoreArt(wanted.game, Modifier.width(92.dp).aspectRatio(616f / 353f).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f)) {
            Text("Choose game files", style = MaterialTheme.typography.titleLarge)
            Text(wanted.game.name, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            Text("${wanted.recipe.platform.label} version", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
    Text("Select how your game is stored on this device.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    val keys = byKeys()
    // First and always whole: they're what the question is about.
    RouteCard(Icons.Outlined.FolderOpen, "Choose a folder", "Select the complete game folder.", Modifier.fillMaxWidth(), Modifier.focusRequester(first), color = PanelColors.item) { choose(false, keys()) }
    RouteCard(Icons.Outlined.FolderZip, "Choose a ZIP archive", "Select a compressed copy of your game.", Modifier.fillMaxWidth(), color = PanelColors.item) { choose(true, keys()) }
    wanted?.let { RequiredFiles(it.recipe) }
    Promise("Your original files are not modified or uploaded.")
    Line()
    IconRow(Icons.Outlined.Computer, "Transfer games from your PC", null, tint = MaterialTheme.colorScheme.primary, onClick = transfer)
    LinkText("Cancel", Modifier.align(Alignment.CenterHorizontally), arrow = false, onClick = cancel)
}

/** How a game gets from a computer to here, in three steps. [ready]: what comes next, for a page that can go on from here. */
@Composable
internal fun TransferSheet(ready: (() -> Unit)?, close: () -> Unit) = PanelDialog(close, bottom = true) {
    val first = remember { FocusRequester() }
    FocusFirst(first)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Transfer games from your PC", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        IconButton(close, Modifier.focusRequester(first).focusRing()) { Icon(Icons.Outlined.Close, "Close") }
    }
    TransferStep(Icons.Outlined.Computer, "1. Find your game folder", "Locate the installed game on your computer.") {
        Text("Steam → Manage → Browse local files", Modifier.fillMaxWidth().background(PanelColors.item, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
    Line()
    TransferStep(Icons.Outlined.Usb, "2. Copy the files", "Transfer the complete folder using USB, an SD card or your preferred file transfer method.")
    Line()
    TransferStep(Icons.Outlined.FolderOpen, "3. Import into PortHub", "Select the copied folder or ZIP archive. PortHub checks the files and prepares the port.")
    InfoPanel("Keep the original folder structure intact.", null, icon = Icons.Outlined.Info)
    PrimaryButton(if (ready != null) "Ready to import" else "Got it", onClick = ready ?: close)
}

@Composable
private fun TransferStep(icon: ImageVector, title: String, text: String, more: @Composable () -> Unit = {}) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    IconTile(icon)
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        more()
    }
}

/**
 * What PortHub makes of the chosen files: while it looks, which game it is, and what's wrong and how to go on. How the port fits the
 * device is said apart from it, because good files can still be of a game this device can't run.
 */
@Composable
internal fun FileCheckScreen(back: () -> Unit, list: () -> Unit, storage: () -> Unit, done: (String) -> Unit) {
    val s = PortHubApp.services
    val state by s.imports.state.collectAsStateWithLifecycle()
    val games = importable()
    var asking by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(false) }
    val now = state
    val several = now is ImportState.Checked && now.matches.size > 1
    val match = (now as? ImportState.Checked)?.match
    /** The game the next files are for: the one on screen, if the player chose it. */
    val wanted = s.imports.wanted
    val leave = { if (several && match != null) s.imports.choose(null) else back() }
    androidx.activity.compose.BackHandler { leave() }
    AddPage("Import PC games", leave) { wide, first ->
        LaunchedEffect(now::class, match) { withFrameNanos { }; runCatching { first.requestFocus() } }
        when (now) {
            ImportState.None -> {}
            is ImportState.Checking -> Reach(wide, top = {
                wanted?.let { FilesOf(it.game, now.source) }
                Text("Checking your files", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                CheckCard {
                    CheckRow(if (now.reading) Mark.GOOD else Mark.BUSY, if (now.reading) "${count(now.files)} found" else "Looking through \"${now.source.name}\"" + if (now.files > 0) ": ${count(now.files)}" else "")
                    CheckRow(if (now.reading) Mark.BUSY else Mark.LATER, if (wanted != null) "Checking that it's ${wanted.game.name}" else "Finding out which game it is")
                }
                Text("A big game on a slow SD card can take a few minutes.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            }) { SecondaryButton("Cancel", Modifier.focusRequester(first), onClick = back) }
            is ImportState.Failed -> Result(wide, {
                Headline(Icons.Outlined.ErrorOutline, "PortHub couldn't read those files", MaterialTheme.colorScheme.error)
                Text(now.message, Modifier.padding(horizontal = 4.dp), color = PanelColors.subtle)
            }) {
                MainLast(wide, { PrimaryButton("Choose different files", Modifier.focusRequester(first)) { asking = true } }) { SecondaryButton("Check these again") { s.imports.check(now.source, wanted, games.map { it.game }) } }
            }
            is ImportState.Checked -> when {
                now.matches.isEmpty() -> Result(wide, { stop ->
                    // A question to answer, not something that went wrong.
                    val align = if (wide) Alignment.Start else Alignment.CenterHorizontally
                    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = if (wide) 0.dp else 16.dp), Arrangement.spacedBy(8.dp), align) {
                        IconTile(Icons.Outlined.ImageSearch)
                        Text("Which game is this?", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
                        Text("PortHub couldn't tell from the files.", color = PanelColors.subtle)
                    }
                    CheckCard(stop) {
                        Under(if (now.source.zip) "Selected ZIP" else "Selected folder")
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(if (now.source.zip) Icons.Outlined.FolderZip else Icons.Outlined.FolderOpen, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(now.source.name, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }, { stop ->
                    CheckCard(stop) {
                        Text("What you can do", style = MaterialTheme.typography.titleMedium)
                        Text("Pick the game yourself, and PortHub checks these files for it.")
                        Under("If this isn't the complete game, choose its own folder instead, the one with its program in it.")
                    }
                }) {
                    MainLast(wide, { PrimaryButton("Pick the game", Modifier.focusRequester(first), onClick = list) }) { SecondaryButton("Choose different files") { asking = true } }
                }
                match == null -> Reach(wide, top = {
                    Text("PortHub found ${now.matches.size} games", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleLarge)
                    now.matches.forEachIndexed { i, m -> MatchCard(m, if (i == 0) Modifier.focusRequester(first) else Modifier) { s.imports.choose(i) } }
                }) { SecondaryButton("Choose different files") { asking = true } }
                else -> Verdict(now.source, match, wide, first, { asking = true }, list, { s.imports.check(now.source, null, games.map { it.game }) }.takeIf { wanted != null }, storage) { start, anyway ->
                    s.imports.use(now.source, match, anyway)
                    s.shelf.setPort(match.game.key, match.recipe.id)
                    s.imports.setUp.value = match.recipe.id.takeIf { start }
                    done(match.game.key)
                }
            }
        }
    }
    if (asking) ChooseFilesSheet(wanted, { zip, keys -> asking = false; s.imports.pick(zip, keys, wanted, games.map { g -> g.game }) }, { asking = false; guide = true }) { asking = false }
    if (guide) TransferSheet({ guide = false; asking = true }) { guide = false }
}

private fun count(files: Int) = if (files == 1) "1 file" else "%,d files".format(files)

private enum class Mark { GOOD, BAD, WARN, INFO, BUSY, LATER }

/**
 * A result: what was found ([info]), what goes with it ([side]), and the buttons, which stay in place while the rest scrolls, so large text can't
 * push them away. Sideways the buttons are under [side]. What's to read gets a modifier that makes it a stop for a controller when it doesn't all fit.
 */
@Composable
private fun ColumnScope.Result(wide: Boolean, info: @Composable ColumnScope.(Modifier) -> Unit, side: @Composable ColumnScope.(Modifier) -> Unit = {}, actions: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    @Composable fun stop(s: androidx.compose.foundation.ScrollState) = if (s.maxValue in 1..<Int.MAX_VALUE) Modifier.focusRing(Corner).focusable() else Modifier
    if (wide) Row(Modifier.weight(1f), Arrangement.spacedBy(20.dp)) {
        val beside = rememberScrollState()
        Column(Modifier.weight(0.55f).verticalScroll(scroll).padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) { info(stop(scroll)) }
        Column(Modifier.weight(0.45f).padding(bottom = 8.dp), Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(beside), Arrangement.spacedBy(10.dp)) { side(stop(beside)) }
            actions()
        }
    } else {
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(top = 4.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp)) { info(stop(scroll)); side(stop(scroll)) }
        Column(Modifier.padding(top = 4.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp), content = actions)
    }
}

/** Upright the main button is the lowest, near the thumb; sideways it's the first. */
@Composable
private fun MainLast(wide: Boolean, main: @Composable () -> Unit, other: @Composable () -> Unit) { if (wide) { main(); other() } else { other(); main() } }

@Composable
private fun CheckCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(14.dp), Arrangement.spacedBy(10.dp), content = content)

@Composable
private fun CheckRow(mark: Mark, text: String, under: @Composable () -> Unit = {}) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    val size = Modifier.padding(top = 1.dp).size(20.dp)
    when (mark) {
        Mark.GOOD -> Icon(Icons.Outlined.Check, "Good", size, tint = PanelColors.good)
        Mark.BAD -> Icon(Icons.Outlined.Close, "Problem", size, tint = MaterialTheme.colorScheme.error)
        Mark.WARN -> Icon(Icons.Outlined.WarningAmber, "Warning", size, tint = MaterialTheme.colorScheme.tertiary)
        Mark.INFO -> Icon(Icons.Outlined.Info, "Note", size, tint = PanelColors.noticeLine)
        Mark.BUSY -> CircularProgressIndicator(size.padding(2.dp), strokeWidth = 2.dp)
        Mark.LATER -> Icon(Icons.Outlined.MoreHoriz, null, size, tint = PanelColors.subtle)
    }
    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
        Text(text, color = if (mark == Mark.LATER) PanelColors.subtle else Color.White)
        under()
    }
}

@Composable
private fun Headline(icon: ImageVector, text: String, color: Color, under: String? = null) = Row(Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(26.dp), tint = color)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        under?.let { Under(it) }
    }
}

@Composable
private fun FilesOf(game: LibraryGame, source: LocalSource) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    PortraitCover(game, Modifier.width(60.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)))
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Text(game.name, style = MaterialTheme.typography.titleLarge)
        Text((if (source.zip) "ZIP: " else "Folder: ") + source.name, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** What comparing with the store's own list found. A mod or an unlisted version differs too, so the player may go on after a warning. */
@Composable
private fun SameAsOriginal(c: dev.porthub.builds.Comparison) {
    if (c.same) return CheckRow(Mark.GOOD, "Same files as the original from ${c.store.label}" + c.version?.let { ", version $it" }.orEmpty())
    val names = c.added.map { "$it (not in the original)" } + c.changed
    CheckRow(Mark.WARN, if (names.size == 1) "1 file differs from the original from ${c.store.label}" else "${names.size} files differ from the original from ${c.store.label}") {
        FileRows(names.take(MAX_NAMES))
        if (names.size > MAX_NAMES) Text("and ${names.size - MAX_NAMES} more, under file details", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        Text("This can be a mod, a version PortHub has no list of, or a damaged copy. If you didn't expect it, get the game from the store again.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    }
}

private const val MAX_NAMES = 5

/** The warning before files are used that PortHub can't vouch for. It takes a tick as well as a press, so nobody goes past it by accident. */
@Composable
private fun AnywaySheet(m: LocalMatch, doubt: LocalMatch.Doubt, back: () -> Unit, use: () -> Unit) = PanelDialog(back, bottom = true) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Another reason is another question.
    var understood by rememberSaveable(doubt) { mutableStateOf(false) }
    Headline(Icons.Outlined.WarningAmber, "Use these files anyway?", MaterialTheme.colorScheme.error)
    Text(
        when (doubt) {
            LocalMatch.Doubt.OTHER_GAME -> "PortHub couldn't recognise these files as ${m.game.name}."
            LocalMatch.Doubt.WRONG_VERSION -> "This copy of ${m.game.name} isn't a version the port is made for."
            LocalMatch.Doubt.MISSING -> "Files that ${m.recipe.name} looks for aren't in this copy."
            LocalMatch.Doubt.UNFINISHED -> "PortHub hasn't finished comparing these files with the original. If you go on now, that check is skipped."
            LocalMatch.Doubt.CHANGED -> "Some of these files aren't the ones the store shipped."
        },
    )
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f), Corner).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        CheckRow(Mark.WARN, "The files could be harmful") { Under("Changed game files can hold malware. PortHub doesn't scan for it, and what's in them can run on your device with every permission you give the game.") }
        CheckRow(Mark.WARN, "The game may not work") { Under("It may not install or start, it may crash, and it can damage its saves. Back up your saves first, and don't upload saves from this copy to the cloud until you know it works.") }
        CheckRow(Mark.WARN, "You do this at your own risk") { Under("PortHub and the port's makers can't help with problems these files cause. Only go on with a game you own, from a source you trust.") }
    }
    Row(
        Modifier.fillMaxWidth().focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).toggleable(understood, role = Role.Checkbox) { understood = it }.heightIn(min = 48.dp).padding(horizontal = 4.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Checkbox(understood, onCheckedChange = null)
        Text("I understand the risks and want to use these files", Modifier.weight(1f))
    }
    SecondaryButton("Use these files anyway", enabled = understood, onClick = use)
    PrimaryButton(if (doubt == LocalMatch.Doubt.UNFINISHED) "Wait for the check" else "Go back", Modifier.focusRequester(first), onClick = back)
}

/** How much of the free room the copy takes, in words and as a bar. */
@Composable
private fun StorageNeed(bytes: Long, free: Long) = Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(6.dp)) {
    val full = bytes >= free
    val color = if (full) MaterialTheme.colorScheme.tertiary else PanelColors.good
    Text(if (full) "Not enough storage" else "Storage required", style = MaterialTheme.typography.bodyMedium, color = if (full) color else PanelColors.subtle)
    Row {
        Text(formatSize(bytes), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text("${formatSize(free)} free", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    }
    // Always a little of it, so a small game doesn't look like a broken bar.
    val part = if (free <= 0) 1f else (bytes.toFloat() / free).coerceIn(0.02f, 1f)
    Box(Modifier.fillMaxWidth().height(6.dp).background(PanelColors.item, RoundedCornerShape(3.dp))) { Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(color, RoundedCornerShape(3.dp))) }
}

@Composable
private fun Under(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)

/**
 * One game's result. [others]: look for other games in the same files. [go] gets whether the setup starts at once, and whether the player
 * was warned about the files and uses them all the same.
 */
@Composable
private fun ColumnScope.Verdict(
    source: LocalSource, m: LocalMatch, wide: Boolean, first: FocusRequester, again: () -> Unit, list: () -> Unit, others: (() -> Unit)?, storage: () -> Unit, go: (Boolean, Boolean) -> Unit,
) {
    val s = PortHubApp.services
    val os = m.recipe.platform.label
    val profile by s.device.profile.collectAsStateWithLifecycle()
    val fit = remember(profile, m) { s.device.check(m.recipe) }
    var free by remember(m) { mutableLongStateOf(s.imports.freeSpace(m.game)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(m) { free = s.imports.freeSpace(m.game); onPauseOrDispose { } }
    val full = m.bytes >= free
    val original by s.imports.original.collectAsStateWithLifecycle()
    val good = m.verdict == LocalMatch.Verdict.READY
    val doubt = m.doubt(original)
    var asking by rememberSaveable(m.recipe.id, source.uri) { mutableStateOf(false) }
    fun start() { if (doubt == null) go(true, false) else asking = true }
    // The check may finish, all fine, while the question is open.
    LaunchedEffect(doubt) { if (doubt == null) asking = false }
    if (asking && doubt != null) AnywaySheet(m, doubt, { asking = false }) { asking = false; go(true, true) }
    var details by rememberSaveable(m.recipe.id, source.uri) { mutableStateOf(false) }
    val same = (original as? OriginalState.Done)?.result
    /** The names behind the checks, whole: the missing ones, the changed ones, or what the port asks for. */
    val names = when {
        m.missing.isNotEmpty() -> m.missing
        same != null && !same.same -> same.added.map { "$it (not in the original)" } + same.changed
        else -> LocalCheck.files(m.recipe)
    }
    /** The page asks for other files. */
    val refused = !good || doubt == LocalMatch.Doubt.CHANGED
    val left: @Composable ColumnScope.(Modifier) -> Unit = { stop ->
        FilesOf(m.game, source)
        when (m.verdict) {
            LocalMatch.Verdict.READY ->
                if (doubt == LocalMatch.Doubt.CHANGED) Headline(Icons.Outlined.WarningAmber, "Not the store's original files", MaterialTheme.colorScheme.tertiary, "Some files have been changed, or come from a version PortHub doesn't know.")
                else Headline(Icons.Outlined.CheckCircle, "Ready to set up", PanelColors.good, "PortHub found the files it needs.")
            LocalMatch.Verdict.MISSING -> Headline(Icons.Outlined.WarningAmber, "Some files are missing", MaterialTheme.colorScheme.tertiary, "PortHub recognised the game, but not everything the port needs is there.")
            LocalMatch.Verdict.WRONG_VERSION -> Headline(Icons.Outlined.ErrorOutline, "This copy can't be used", MaterialTheme.colorScheme.error)
            LocalMatch.Verdict.OTHER_GAME -> Headline(Icons.Outlined.ErrorOutline, "This doesn't look like ${m.game.name}", MaterialTheme.colorScheme.error)
        }
        CheckCard(stop) {
            Text("Game files", style = MaterialTheme.typography.titleMedium)
            if (m.verdict == LocalMatch.Verdict.OTHER_GAME) CheckRow(Mark.BAD, "Game not recognised") { Text(m.problem.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle) }
            else if (!good) CheckRow(Mark.GOOD, "Game identified")
            when (m.verdict) {
                LocalMatch.Verdict.WRONG_VERSION -> CheckRow(Mark.BAD, "Not a version the port can use") { Text(m.problem.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle) }
                LocalMatch.Verdict.MISSING -> CheckRow(Mark.WARN, if (m.missing.size == 1) "1 required file not found" else "${m.missing.size} required files not found") {
                    FileRows(m.missing.take(MAX_NAMES), MaterialTheme.colorScheme.tertiary)
                    if (m.missing.size > MAX_NAMES) Under("and ${m.missing.size - MAX_NAMES} more, under file details")
                }
                LocalMatch.Verdict.READY -> CheckRow(Mark.GOOD, "Required files found")
                else -> {}
            }
            if (m.problem == null) {
                CheckRow(Mark.GOOD, "$os version")
                // Never in the way: another store's copy or an update is just as likely as anything bad.
                if (good && m.tested == true) CheckRow(Mark.GOOD, "A version PortHub tested")
                (original as? OriginalState.Comparing)?.let { CheckRow(Mark.BUSY, it.part?.let { p -> "Comparing with the store's original, ${(p * 100).toInt()}%" } ?: "Looking for the store's list of files\u2026") }
                if (same != null) SameAsOriginal(same)
                Line()
                StorageNeed(m.bytes, free)
            }
        }
        // A note of its own, not one of the checks: it isn't something that went wrong.
        if (good && m.tested == false && doubt != LocalMatch.Doubt.CHANGED) InfoPanel(
            "Version not tested yet",
            "Your files have what the port needs. PortHub hasn't tried this version of the game, but you can still set it up." +
                if (original == null) " There's no list from the store to compare it with, so PortHub can't tell whether the files are the original ones." else "",
            stop, Icons.Outlined.Info,
        )
        when (m.verdict) {
            LocalMatch.Verdict.MISSING -> CheckCard(stop) {
                Text("How to fix this", style = MaterialTheme.typography.titleMedium)
                Step(Icons.Outlined.FolderOpen, "Choose the complete game folder, the one with the game's program in it.")
                Line()
                Step(Icons.Outlined.Computer, "If they're missing on your PC too, repair the game there and copy it again. In Steam: right-click the game, Properties, Installed Files, Verify integrity of game files.")
            }
            LocalMatch.Verdict.OTHER_GAME, LocalMatch.Verdict.WRONG_VERSION -> RequiredFiles(m.recipe, stop)
            else -> {}
        }
        if (wide) Promise("Your original files stay unchanged.")
        // Missing and changed files are named above already, unless there are many.
        if (m.problem == null && names.isNotEmpty() && (names.size > MAX_NAMES || !refused)) {
            LinkText(if (details) "Hide file details" else "View file details", arrow = false, color = MaterialTheme.colorScheme.primary) { details = !details }
            // In pieces, so a controller can go through a long list.
            if (details) names.chunked(8).forEach { part -> CheckCard(stop) { FileRows(part, if (m.missing.isEmpty()) PanelColors.subtle else MaterialTheme.colorScheme.tertiary) } }
        }
    }
    val beside: @Composable ColumnScope.(Modifier) -> Unit = { stop ->
        if (m.problem == null) DeviceAdvice(fit, stop)
        // Sideways it's with the files, since there's little room over the buttons.
        if (!wide) Promise("Your original files stay unchanged.")
    }
    // The comparison can put another main button in this one's place, and the focus goes with the old one.
    LaunchedEffect(refused) { if (refused && good) { withFrameNanos { }; runCatching { first.requestFocus() } } }
    val buttons: @Composable ColumnScope.() -> Unit = {
        val pair: @Composable (@Composable () -> Unit, @Composable () -> Unit) -> Unit = { main, other -> MainLast(wide, main, other) }
        val links: @Composable () -> Unit = {
            if (others != null && m.problem != null) LinkText("Look for other games in these files", arrow = false, onClick = others)
            if (others == null) LinkText("Not the right game?", arrow = false, color = MaterialTheme.colorScheme.primary, onClick = list)
        }
        if (!wide) links()
        val anyway: @Composable () -> Unit = { SecondaryButton(if (doubt == null) "Continue anyway" else "Use these files anyway") { start() } }
        when {
            refused -> pair({ PrimaryButton("Choose different files", Modifier.focusRequester(first), onClick = again) }) {
                if (m.usable && fit.fit != Fit.BLOCKED) {
                    if (m.verdict == LocalMatch.Verdict.MISSING) Text("Setup may fail when required files are missing.", Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    anyway()
                }
            }
            fit.fit == Fit.BLOCKED -> PrimaryButton("Open the game's page", Modifier.focusRequester(first)) { go(false, false) }
            full -> pair({ PrimaryButton("Free up space", Modifier.focusRequester(first), onClick = storage) }, anyway)
            else -> pair({ PrimaryButton("Continue to setup", Modifier.focusRequester(first)) { start() } }) { SecondaryButton("Choose different files", onClick = again) }
        }
        if (wide) links()
    }
    Result(wide, left, beside, buttons)
}

/** One thing to do, with a picture of where. */
@Composable
private fun Step(icon: ImageVector, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Icon(icon, null, Modifier.padding(top = 1.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun DeviceAdvice(c: dev.porthub.device.Compatibility, modifier: Modifier = Modifier) {
    val warn = c.fit == Fit.LIMITED || c.fit == Fit.BLOCKED
    // By name, so it can't be taken for a word about the files.
    if (!warn) return CheckCard(modifier) {
        Text("Device compatibility", style = MaterialTheme.typography.titleMedium)
        FitLine(c.fit)
        if (c.fit == Fit.MEETS) Under("Actual performance may vary.")
    }
    val color = c.fit.color()
    Row(modifier.fillMaxWidth().background(color.copy(alpha = 0.14f), Corner).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Outlined.WarningAmber, null, Modifier.size(20.dp), tint = color)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Device compatibility", style = MaterialTheme.typography.titleMedium)
            Text(c.fit.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = color)
            Text(if (c.fit == Fit.BLOCKED) "This is about the port, not your files." else "This is about the port, not your files. You can still try it.", style = MaterialTheme.typography.bodyMedium)
            (c.blocks + c.advice).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle) }
        }
    }
}

/** One of several games found in the same files. */
@Composable
private fun MatchCard(m: LocalMatch, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().focusRing(RouteShape).clip(RouteShape).background(PanelColors.panel).clickable(role = Role.Button, onClick = onClick).padding(12.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    PortraitCover(m.game, Modifier.width(56.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)))
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Text(m.game.name, style = MaterialTheme.typography.titleMedium)
        if (m.problem == null) Text("${m.recipe.platform.label} version · ${formatSize(m.bytes)}", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        val good = m.verdict == LocalMatch.Verdict.READY
        Text(
            when (m.verdict) { LocalMatch.Verdict.READY -> "Files are ready"; LocalMatch.Verdict.MISSING -> "Some files are missing"; else -> "This copy can't be used" },
            style = MaterialTheme.typography.bodyMedium, color = if (good) PanelColors.good else MaterialTheme.colorScheme.tertiary,
        )
    }
    Icon(Icons.Outlined.ChevronRight, null)
}

/** The player's own console backups. Keys and firmware are only mentioned: few ports need them. */
@Composable
internal fun ImportConsoleScreen(back: () -> Unit, system: () -> Unit) = AddPage("Import console games", back) { _, first ->
    Column(Modifier.widthIn(max = Dim.column).verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Box(Modifier.focusRequester(first).focusGroup()) { BackupsCard() }
        InfoPanel("Your files stay on your device", "PortHub never downloads games or ROMs, and doesn't upload yours.")
        LinkText("Some ports also need keys or firmware", onClick = system)
    }
}

/** Settings, Game sources: everything that's set up from the player's own files. */
@Composable
internal fun GameSources(add: () -> Unit) {
    val s = PortHubApp.services
    val sources by s.vault.sources.collectAsStateWithLifecycle()
    val library by s.library.collectAsStateWithLifecycle()
    val others by s.discover.collectAsStateWithLifecycle()
    val names = remember(library, others) { (library + others).associate { it.key to it } }
    GroupLabel("PC game files", Modifier.padding(start = 4.dp, top = 4.dp))
    if (sources.isEmpty()) Text("No PC game files chosen yet.", Modifier.padding(horizontal = 8.dp), color = PanelColors.subtle)
    sources.forEach { (key, source) ->
        val game = names[key]
        Row(Modifier.fillMaxWidth().heightIn(min = Dim.row).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(game?.name ?: "A game PortHub no longer lists", fontWeight = FontWeight.SemiBold)
                Text((if (source.zip) "ZIP: " else "Folder: ") + source.name, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                if (source.unchecked != null) Text("Used without passing the check", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
            }
            TextButton({ s.vault.clear(key) }, Modifier.focusRing(RoundedCornerShape(20.dp))) { Text("Forget") }
        }
    }
    if (sources.isNotEmpty()) Text("Forgetting one leaves the files where they are, and installed games keep working.", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    GroupLabel("Console files", Modifier.padding(start = 4.dp, top = 8.dp))
    BackupsCard()
    LinkText("Add games", onClick = add)
}
