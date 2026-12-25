package dev.porthub.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.border
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Menu
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.GridView as GridOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material.icons.filled.ViewComfy
import androidx.compose.material.icons.filled.ViewHeadline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.porthub.store.Art
import dev.porthub.store.Artwork
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.porthub.PortHubApp
import dev.porthub.ports.Offers
import dev.porthub.ports.Recipe
import dev.porthub.ports.SetupLevel
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.store.Systems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [ports]: installers PortHub can set up for this copy, as its game page offers them (hand-written recipes that
 * aren't "unavailable", plus catalog ports with an APK). A store game doesn't count ports of a console release,
 * which need the console copy. [recipes]: how many of them are hand-written. [level]: the best [SetupLevel] among them.
 * [selfBuilt]: "unavailable" recipes (an APK the player builds themselves) whose app is installed; they count as ports.
 */
internal data class LibRow(
    val game: LibraryGame,
    val ports: Int,
    val recipes: Int,
    val level: SetupLevel? = null,
    val installable: List<Recipe> = emptyList(),
    val selfBuilt: List<Recipe> = emptyList(),
    /** Why the ports PortHub knows can't be set up. Null when one can, or when it knows none. */
    val unavailable: String? = null,
) {
    /** Whether [words] are in the game's name, or in another name it's sold under. */
    fun matches(words: String): Boolean {
        val plain = dev.porthub.ports.Catalog.normalize(words)
        return game.name.contains(words.trim(), true) ||
            plain.isNotEmpty() && (listOf(game.name) + installable.flatMap { listOfNotNull(it.game) + it.aliases }).any { plain in dev.porthub.ports.Catalog.normalize(it) }
    }
    val mods: Boolean get() = (installable + selfBuilt).any { it.supportsMods }
}

/**
 * A row plus what changes without the library changing: installed ports and play history. [copies]: the keys of this game
 * in every store it's owned in. [spare]: another copy stands for the game, so only its own store's tab shows this one.
 */
internal data class Shown(val row: LibRow, val installed: Boolean, val played: Long, val added: Long, val copies: List<String> = listOf(row.game.key), val spare: Boolean = false) {
    val game get() = row.game
    fun isFavourite(favourites: Set<String>) = copies.any { it in favourites }
}

/**
 * The last computed rows, kept across opening a game: LibraryScreen remounts on return, and recomputing
 * every game's offers there made Back hitch. Keyed by the inputs that determine the rows.
 */
private object LibraryRowsCache {
    var library: List<LibraryGame>? = null
    var catalogPorts: List<dev.porthub.ports.CatalogPort>? = null
    var installed: Set<String>? = null
    var rows: List<LibRow> = emptyList()
}

internal enum class LibView(val label: String) {
    GRID("Grid"), LIST("List"), COMPACT("Compact"), COVERS("Covers"), CAROUSEL("Carousel")
}

internal enum class LibSort(val label: String) {
    SETUP("Easiest setup"), NAME("Name"), PLAYED("Last played"), ADDED("Recently added")
}

/** Kept outside the screen so tab, search, filters, scroll and focus survive opening a game and coming back. */
internal object LibraryFilters {
    val onlyPorts = mutableStateOf(true)
    val onlyInstalled = mutableStateOf(false)
    val onlyFavourites = mutableStateOf(false)
    val onlyMods = mutableStateOf(false)
    val level = mutableStateOf<SetupLevel?>(null)
    val store = mutableStateOf<Store?>(null)
    val query = mutableStateOf("")
    /** Console filter inside the Consoles tab ("n64", "switch"), or null for all. */
    val system = mutableStateOf<String?>(null)
    /** View and sort are remembered across launches (see [load]). */
    val view = mutableStateOf(LibView.COVERS)
    val sort = mutableStateOf(LibSort.SETUP)
    /** Blurred close-up behind box art that doesn't fill its card. On by default; turning it off saves work while scrolling. */
    val blur = mutableStateOf(true)
    private var loaded = false

    /** The focus id ("g:STEAM:70") of the card the D-pad is on, and the one to move focus to once it's on screen. */
    val focused = mutableStateOf<String?>(null)
    val pendingFocus = mutableStateOf<String?>(null)
    /** Set when a game is opened, so coming back lands on the same card. */
    var returnFocus: String? = null

    /** Moves focus to the card [id] once it's composed. */
    fun focus(id: String?) {
        if (id == null) return
        lastRequested = id
        focused.value = null
        pendingFocus.value = id
    }

    /** The card focus was last sent to: where the first D-pad press goes when the screen opened by touch. */
    var lastRequested: String? = null

    val gridStates = mutableMapOf<LibView, LazyGridState>()
    val carouselState = LazyListState()

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.getSharedPreferences("library_ui", Context.MODE_PRIVATE)
        view.value = runCatching { LibView.valueOf(p.getString("view", null)!!) }.getOrDefault(LibView.COVERS)
        sort.value = runCatching { LibSort.valueOf(p.getString("sort", null)!!) }.getOrDefault(LibSort.SETUP)
        blur.value = p.getBoolean("blur", true)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences("library_ui", Context.MODE_PRIVATE).edit()
            .putString("view", view.value.name).putString("sort", sort.value.name).putBoolean("blur", blur.value).apply()
    }
}

@Composable
fun LibraryScreen(home: Boolean, setHome: (Boolean) -> Unit, onOpen: (String) -> Unit, onAccounts: () -> Unit, onAdd: () -> Unit) {
    val s = PortHubApp.services
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LibraryFilters.load(ctx)
    var extra by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var settingsAt by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    LaunchedEffect(HubGo.next.value) {
        when (HubGo.next.value ?: return@LaunchedEffect) {
            HubGo.To.DISCOVER -> extra = "Discover"
            HubGo.To.SYSTEM_FILES -> { settingsAt = SettingsPage.SYSTEM; extra = "Settings" }
            HubGo.To.STORAGE -> { settingsAt = SettingsPage.STORAGE; extra = "Settings" }
        }
        HubGo.next.value = null
    }
    val owned by s.library.collectAsStateWithLifecycle()
    val unowned by (if (extra == "Discover") s.discover else s.unowned).collectAsStateWithLifecycle()
    val library = remember(owned, unowned) { if (unowned.isEmpty()) owned else owned + unowned }
    val loading by s.libraryLoading.collectAsStateWithLifecycle()
    val catalogPorts by s.catalog.ports.collectAsStateWithLifecycle()
    val historyVersion by s.history.version.collectAsStateWithLifecycle()
    var onlyPorts by LibraryFilters.onlyPorts
    var onlyInstalled by LibraryFilters.onlyInstalled
    var onlyFavourites by LibraryFilters.onlyFavourites
    var onlyMods by LibraryFilters.onlyMods
    val favourites by s.shelf.favourites.collectAsStateWithLifecycle()
    var levelFilter by LibraryFilters.level
    var storeFilter by LibraryFilters.store
    var query by LibraryFilters.query
    var systemFilter by LibraryFilters.system
    val sort by LibraryFilters.sort
    // Phones in portrait: the sort name folds to its icon.
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val rail = config.screenWidthDp >= 650 && config.screenWidthDp > config.screenHeightDp
    val narrow = config.screenWidthDp < 780
    var menu by remember(rail) { mutableStateOf(false) }
    val navFocus = remember { FocusRequester() }
    fun menuAction() {
        if (rail) navFocus.requestFocus() else menu = true
    }

    // Bumped on resume: a port installed or launched while away changes the Installed filter and Continue row.
    // The first resume is this composition itself, so it must not re-run everything below a second time.
    var tick by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { if (resumed) tick++ else resumed = true; onPauseOrDispose {} }

    // Installed packages from one query on IO (refreshed on resume), not a PackageManager call per port.
    val installedPkgs by produceState(initialValue = s.installer.installedPackagesCached(), tick) {
        value = s.installer.refreshInstalledPackages()
    }

    val rows = remember(library, catalogPorts, installedPkgs) {
        if (LibraryRowsCache.library == library && LibraryRowsCache.catalogPorts == catalogPorts && LibraryRowsCache.installed == installedPkgs) {
            LibraryRowsCache.rows
        } else {
            val computed = library.map { g ->
                val offers = Offers.forGame(g, s.recipes, s.catalog.matchesFor(g.name))
                val handWritten = offers.recipes.filter { it.unavailable == null }
                val installable = handWritten + offers.generic.mapNotNull { dev.porthub.Actions.genericRecipe(it, g) }
                val selfBuilt = offers.recipes.filter { it.unavailable != null && s.installer.knownPackage(it) in installedPkgs }
                LibRow(
                    g, installable.size + selfBuilt.size, handWritten.size,
                    level = SetupLevel.best(installable.map { SetupLevel.of(it, s.backups.inputFor(it)) }),
                    installable = installable,
                    selfBuilt = selfBuilt,
                    unavailable = if (installable.isEmpty() && selfBuilt.isEmpty()) offers.recipes.firstNotNullOfOrNull { it.unavailable } else null,
                )
            }
            LibraryRowsCache.library = library; LibraryRowsCache.catalogPorts = catalogPorts
            LibraryRowsCache.installed = installedPkgs; LibraryRowsCache.rows = computed
            computed
        }
    }
    // Stamp games and ports seen for the first time (for "Recently added" and the New row), once loading settles.
    LaunchedEffect(rows, loading) {
        if (!loading && rows.isNotEmpty()) withContext(Dispatchers.IO) {
            s.history.noticeLibrary(rows.filter { it.game.isMine && (!it.game.isPlaceholder || it.ports > 0) }.map { it.game },
                rows.filter { it.ports > 0 }.map { it.game.key }.toSet())
        }
    }
    val copies by s.copies.collectAsStateWithLifecycle()
    val withState = remember(rows, tick, historyVersion, copies, installedPkgs) {
        val byKey = rows.associateBy { it.game.key }
        val spare = copies.values.distinct().flatMap { keys -> keys - s.pickCopy(keys) { (byKey[it]?.ports ?: 0) > 0 } }.toSet()
        rows.map { r ->
            val all = copies[r.game.key] ?: listOf(r.game.key)
            Shown(
                r,
                installed = r.selfBuilt.isNotEmpty() || r.installable.any { s.installer.knownPackage(it) in installedPkgs },
                played = all.maxOf(s.history::lastPlayed),
                // Buying a game again elsewhere doesn't make it new.
                added = all.minOf { maxOf(s.history.added(it), if ((byKey[it]?.ports ?: 0) > 0) s.history.ported(it) else 0L) },
                copies = all, spare = r.game.key in spare,
            )
        }
    }
    val stores = remember(library) { library.filter { !it.isFromFiles }.map { it.store }.distinct().sorted() }
    val tabs: List<Store?> = listOf(null) + (stores + Store.BACKUP).distinct()
    val systems = remember(library) {
        val present = library.filter { it.store == Store.BACKUP }.mapNotNull { it.meta["system"] }.toSet()
        Systems.all.map { it.code }.filter { it in present }
    }
    val shown = remember(home, extra, withState, storeFilter, systemFilter, onlyPorts, onlyInstalled, onlyFavourites, onlyMods, favourites, levelFilter, query, sort) {
        if (home || extra != null) return@remember emptyList<Shown>()
        val setupOrder = compareBy<Shown> { it.row.level?.ordinal ?: Int.MAX_VALUE }
            .thenByDescending { it.row.recipes }.thenByDescending { it.row.ports }.thenBy { it.game.name.lowercase() }
        val filtered = withState
            .filter { if (storeFilter == null) !it.spare else it.game.store == storeFilter && !it.game.isFromFiles }
            // Ports without a backup yet only show in the Consoles tab.
            .filter { !it.game.isPlaceholder || storeFilter == Store.BACKUP }
            .filter { storeFilter != Store.BACKUP || systemFilter == null || it.game.meta["system"] == systemFilter }
            .filter { !onlyPorts || it.row.ports > 0 }
            .filter { !onlyInstalled || it.installed }
            .filter { !onlyFavourites || it.isFavourite(favourites) }
            .filter { !onlyMods || it.row.mods }
            .filter { levelFilter == null || it.row.level == levelFilter }
        filtered
            .filter { query.isBlank() || it.game.name.contains(query, ignoreCase = true) }
            .sortedWith(
                when (sort) {
                    LibSort.SETUP -> setupOrder
                    LibSort.NAME -> compareBy { sortName(it.game.name) }
                    LibSort.PLAYED -> compareByDescending<Shown> { it.played }.then(setupOrder)
                    LibSort.ADDED -> compareByDescending<Shown> { it.added }.thenBy { it.game.name.lowercase() }
                }
            )
    }
    var destinationId by remember { mutableIntStateOf(0) }
    fun browse(store: Store?, installed: Boolean) {
        destinationId++
        menu = false
        query = ""
        levelFilter = null
        systemFilter = null
        onlyPorts = (store == null && !installed) || store == Store.BACKUP
        onlyInstalled = installed
        onlyFavourites = false
        onlyMods = false
        storeFilter = store
        LibraryFilters.gridStates.clear()
        scope.launch { LibraryFilters.carouselState.scrollToItem(0) }
        setHome(false)
    }
    val selected = extra ?: when {
        home -> "Home"
        else -> "Library"
    }
    BackHandler(!home || extra != null) {
        if (extra != null) extra = null else setHome(true)
    }
    val tasks = rememberTasks(withState)
    HubLayout(rail, menu, selected, tasks.count, navFocus, ::menuAction, { menu = false }, { destination ->
        menu = false
        extra = null
        settingsAt = SettingsPage.MAIN
        when (destination) {
            "Settings", "Discover", "Activity" -> extra = destination
            "Home" -> setHome(true)
            else -> browse(null, false)
        }
    }) {
        if (extra == "Discover") {
            DiscoverScreen(withState.filter { !it.spare }, rail, ::menuAction, onOpen, onAdd, onAccounts)
        } else if (extra == "Settings") {
            androidx.compose.runtime.key(settingsAt) { SettingsScreen(rail, ::menuAction, { extra = null }, onAccounts, onAdd, settingsAt, onOpen) }
        } else if (extra == "Activity") {
            ActivityScreen(tasks, rail, ::menuAction, { extra = null }, onOpen)
        } else if (home) {
            HomeScreen(withState, loading, rail, ::menuAction, tasks, { extra = "Activity" }, onOpen, { browse(it, false) }, { browse(null, true) }, onAccounts, onAdd) { extra = "Discover" }
        } else {
            androidx.compose.runtime.key(destinationId) {
                LibraryContent(narrow, rail, ::menuAction, selected, shown, tabs, systems, loading, rows, onOpen, onAdd) { extra = "Discover" }
            }
        }
    }
}

@Composable
private fun LibraryContent(
    narrow: Boolean, rail: Boolean, menuAction: () -> Unit, selected: String,
    shown: List<Shown>, tabs: List<Store?>, systems: List<String>, loading: Boolean,
    rows: List<LibRow>, onOpen: (String) -> Unit, onAdd: () -> Unit, onDiscover: () -> Unit,
) {
    val s = PortHubApp.services
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Art and jobs are collected once here, not per card: a flow subscription per card made scrolling allocate and recompose.
    val artFound by s.art.found.collectAsStateWithLifecycle()
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    fun artFor(game: LibraryGame): Art = artFound[game.key] ?: Artwork.guess(game)
    val showUnowned by s.showUnowned.collectAsStateWithLifecycle()
    var onlyPorts by LibraryFilters.onlyPorts
    var onlyInstalled by LibraryFilters.onlyInstalled
    var onlyFavourites by LibraryFilters.onlyFavourites
    var onlyMods by LibraryFilters.onlyMods
    var levelFilter by LibraryFilters.level
    var storeFilter by LibraryFilters.store
    var query by LibraryFilters.query
    var systemFilter by LibraryFilters.system
    var view by LibraryFilters.view
    var sort by LibraryFilters.sort
    var viewMenu by remember { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(query.isNotEmpty()) }

    val searchFocus = remember { FocusRequester() }
    var jumpLetter by remember { mutableStateOf<Char?>(null) }
    var scrubbing by remember { mutableStateOf(false) }
    val gridState = LibraryFilters.gridStates.getOrPut(view) { LazyGridState() }
    val carouselState = LibraryFilters.carouselState

    fun scrollToGame(index: Int, focusId: String?) {
        scope.launch {
            if (view == LibView.CAROUSEL) carouselState.scrollToItem(index.coerceAtLeast(0))
            else gridState.scrollToItem(index.coerceAtLeast(0))
            LibraryFilters.focus(focusId)
        }
    }
    val currentShown by rememberUpdatedState(shown)
    fun focusedIndex(): Int {
        // Mid-jump the focus hasn't landed yet: carry on from where the last jump sent it.
        val id = LibraryFilters.focused.value ?: LibraryFilters.lastRequested ?: return -1
        if (!id.startsWith("g:")) return -1
        return currentShown.indexOfFirst { it.game.key == id.removePrefix("g:") }
    }
    /** L2/R2: previous or next letter when sorted by name, otherwise a page up or down. */
    fun jump(dir: Int) {
        val list = currentShown
        if (list.isEmpty()) return
        val at = focusedIndex().coerceAtLeast(0)
        val target = if (sort == LibSort.NAME) {
            val letter = letterOf(list[at].game.name)
            if (dir > 0) list.indexOfFirst { letterOf(it.game.name) > letter }.takeIf { it >= 0 } ?: return
            else {
                // Back to the start of this letter, or to the start of the previous one when already there.
                val start = list.indexOfFirst { letterOf(it.game.name) == letter }
                if (start < at) start else list.indexOfFirst { letterOf(it.game.name) == letterOf(list[(start - 1).coerceAtLeast(0)].game.name) }
            }
        } else {
            val page = (if (view == LibView.CAROUSEL) carouselState.layoutInfo.visibleItemsInfo.size
                else gridState.layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
            (at + dir * page).coerceIn(0, list.lastIndex)
        }
        if (sort == LibSort.NAME) jumpLetter = letterOf(list[target].game.name)
        scrollToGame(target, "g:" + list[target].game.key)
    }
    fun switchTab(dir: Int) {
        val i = tabs.indexOf(storeFilter).coerceAtLeast(0)
        storeFilter = tabs[(i + dir + tabs.size) % tabs.size]
    }
    val open = { id: String, key: String ->
        LibraryFilters.returnFocus = id
        onOpen(key)
    }

    // Back from a game: land on the card that opened it. First visit: the first card.
    LaunchedEffect(shown.isNotEmpty()) {
        if (shown.isEmpty()) return@LaunchedEffect
        val visible = if (view == LibView.CAROUSEL) carouselState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
        LibraryFilters.focus(LibraryFilters.returnFocus ?: ("g:" + shown[visible.coerceIn(shown.indices)].game.key))
        LibraryFilters.returnFocus = null
    }
    // A new tab, sort, view or filter: back to the top, on the first card.
    var firstRun by remember { mutableStateOf(true) }
    LaunchedEffect(storeFilter, sort, view, onlyPorts, onlyInstalled, onlyFavourites, onlyMods, levelFilter, systemFilter) {
        if (firstRun) { firstRun = false; return@LaunchedEffect }
        LibraryFilters.save(ctx)
        if (view == LibView.CAROUSEL) carouselState.scrollToItem(0) else gridState.scrollToItem(0)
        val first = currentShown.firstOrNull() ?: return@LaunchedEffect
        LibraryFilters.focus(("g:" + first.game.key))
    }
    LaunchedEffect(Unit) { Gamepad.triggers.collect { jump(it) } }
    LaunchedEffect(jumpLetter, scrubbing) { if (jumpLetter != null && !scrubbing) { delay(700); jumpLetter = null } }
    val rootFocus = remember { FocusRequester() }
    // Hold focus on the screen only when no card could take it (opened by touch): see dpadEntry.
    LaunchedEffect(Unit) { delay(400); if (LibraryFilters.focused.value == null) runCatching { rootFocus.requestFocus() } }
    fun closeSearch() {
        query = ""
        searching = false
        scrollToGame(0, currentShown.firstOrNull()?.let { "g:" + it.game.key })
    }
    BackHandler(searching) { closeSearch() }
    LaunchedEffect(searching) { if (searching) runCatching { searchFocus.requestFocus() } }

    // Nothing of the player's own yet: say what comes here, and leave out the filters.
    if (!loading && query.isBlank() && storeFilter != Store.BACKUP && rows.all { it.game.isPlaceholder }) return EmptyLibrary(rail, menuAction, selected, onAdd, onDiscover) { storeFilter = Store.BACKUP }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().dpadEntry(rootFocus) {
                LibraryFilters.focus(LibraryFilters.lastRequested ?: currentShown.firstOrNull()?.let { "g:" + it.game.key })
            }.onPreviewKeyEvent { e ->
                when (Gamepad.button(e)) {
                    Gamepad.Button.L1 -> { switchTab(-1); true }
                    Gamepad.Button.R1 -> { switchTab(1); true }
                    Gamepad.Button.L2 -> { jump(-1); true }
                    Gamepad.Button.R2 -> { jump(1); true }
                    Gamepad.Button.X -> { viewMenu = true; true }
                    Gamepad.Button.Y -> { searching = true; scope.launch { delay(50); runCatching { searchFocus.requestFocus() } }; true }
                    Gamepad.Button.SELECT -> { filterMenu = true; true }
                    else -> false
                }
            },
        ) {
            Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!rail) IconButton(onClick = menuAction, modifier = Modifier.focusRing(CircleShape)) {
                    Icon(Icons.Default.Menu, "Navigation")
                }
                if (searching) {
                    SearchField(
                        query, { query = it }, searchFocus,
                        onClose = ::closeSearch,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(selected, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    IconButton(onClick = { searching = true }, modifier = Modifier.focusRing(CircleShape)) {
                        Icon(Icons.Default.Search, "Search (Y)")
                    }
                    IconButton(onClick = onAdd, modifier = Modifier.focusRing(CircleShape)) { Icon(Icons.Default.Add, "Add games", tint = MaterialTheme.colorScheme.primary) }
                }
                Box {
                    TextButton(onClick = { viewMenu = true }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                        Icon(view.icon(), "View and sort", Modifier.size(20.dp))
                        if (!narrow) Text(" ${sort.label}", maxLines = 1)
                        KeyHint("X", Modifier.padding(start = 6.dp))
                    }
                    DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                        MenuTitle("View")
                        LibView.entries.forEach { v ->
                            DropdownMenuItem(
                                modifier = Modifier.focusTint(),
                                text = { Text(v.label) },
                                leadingIcon = { Icon(v.icon(), null) },
                                trailingIcon = { if (view == v) Icon(Icons.Default.Check, null) },
                                onClick = { view = v; viewMenu = false },
                            )
                        }
                        HorizontalDivider()
                        MenuTitle("Sort by")
                        LibSort.entries.forEach { o ->
                            DropdownMenuItem(
                                modifier = Modifier.focusTint(),
                                text = { Text(o.label) },
                                trailingIcon = { if (sort == o) Icon(Icons.Default.Check, null) },
                                onClick = { sort = o; viewMenu = false },
                            )
                        }
                    }
                }
                Box {
                    IconButton(onClick = { filterMenu = true }, modifier = Modifier.focusRing(CircleShape)) {
                        Icon(Icons.Default.FilterList, "Filters (Select)",
                            tint = if (onlyInstalled || onlyFavourites || onlyMods || levelFilter != null || (systemFilter != null && storeFilter == Store.BACKUP))
                                MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                        MenuTitle("Show")
                        CheckItem("Has a port", onlyPorts) { onlyPorts = !onlyPorts }
                        CheckItem("Installed", onlyInstalled) { onlyInstalled = !onlyInstalled }
                        CheckItem("Favourites", onlyFavourites) { onlyFavourites = !onlyFavourites }
                        CheckItem("Mod support", onlyMods) { onlyMods = !onlyMods }
                        CheckItem("Games outside your libraries", showUnowned) { s.setShowUnowned(!showUnowned) }
                        HorizontalDivider()
                        MenuTitle("Setup")
                        CheckItem("Any", levelFilter == null) { levelFilter = null }
                        SetupLevel.entries.forEach { l -> CheckItem(l.label, levelFilter == l) { levelFilter = if (levelFilter == l) null else l } }
                        if (storeFilter == Store.BACKUP && systems.isNotEmpty()) {
                            HorizontalDivider()
                            MenuTitle("Console")
                            CheckItem("All consoles", systemFilter == null) { systemFilter = null }
                            systems.forEach { sys -> CheckItem(Systems.label(sys), systemFilter == sys) { systemFilter = sys } }
                        }
                    }
                }
                IconButton(onClick = s::refreshAll, modifier = Modifier.focusRing(CircleShape)) { Icon(Icons.Default.Refresh, "Refresh") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (tabs.size > 2) KeyHint("LB")
                tabs.forEach { st ->
                    val active = storeFilter == st
                    val title = st?.label ?: if (onlyPorts && !onlyInstalled) "All ports" else "All"
                    TabLabel(if (active) "$title (${shown.size})" else title, active) { storeFilter = st }
                }
                if (tabs.size > 2) KeyHint("RB")
                // What narrows the list, in view: tap one to turn it off. Installed is always here, being the one used most.
                ActiveFilter("Installed", onlyInstalled) { onlyInstalled = !onlyInstalled }
                if (onlyFavourites) ActiveFilter("Favourites", true) { onlyFavourites = false }
                if (onlyMods) ActiveFilter("Mod support", true) { onlyMods = false }
                levelFilter?.let { ActiveFilter(it.label, true) { levelFilter = null } }
                systemFilter?.takeIf { storeFilter == Store.BACKUP }?.let { ActiveFilter(Systems.label(it), true) { systemFilter = null } }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            else Spacer(Modifier.height(2.dp))
            UpdateBanner()

            val summary = buildString {
                append(if (shown.size == 1) "1 game" else "${shown.size} games")
                if (storeFilter == Store.BACKUP && systemFilter != null) append(" · ${Systems.label(systemFilter)}")
                if (onlyInstalled) append(" · installed")
                levelFilter?.let { append(" · ${it.label}") }
                if (query.isNotBlank()) append(" matching \"$query\"")
                if (storeFilter == null && !onlyInstalled && levelFilter == null && query.isBlank()) {
                    append(" · ${rows.count { !it.game.isPlaceholder && !it.game.isUnowned }} in your libraries")
                }
            }

            if (loading && shown.isEmpty() && query.isBlank()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Reading your libraries…", Modifier.padding(top = 12.dp))
                    }
                }
                return@Column
            }
            if (shown.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Text(
                        if (query.isNotBlank()) "No games match \"$query\"." else "No games with these filters.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                return@Column
            }

            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (view == LibView.CAROUSEL) {
                    Carousel(shown, carouselState, summary, open, jobs, artFound)
                } else {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = when (view) {
                            LibView.GRID -> GridCells.Adaptive(150.dp)
                            LibView.LIST -> GridCells.Adaptive(400.dp)
                            LibView.COMPACT -> GridCells.Adaptive(270.dp)
                            else -> GridCells.Adaptive(if (narrow) 90.dp else 114.dp)
                        },
                        contentPadding = PaddingValues(start = 12.dp, end = if (sort == LibSort.NAME) 44.dp else 12.dp, top = 4.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (view == LibView.COMPACT) 6.dp else 10.dp),
                        verticalArrangement = Arrangement.spacedBy(if (view == LibView.COMPACT) 4.dp else 10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(shown.size, key = { "g:" + shown[it].game.key }, contentType = { view.name }) { i ->
                            val r = shown[i]
                            val id = "g:" + r.game.key
                            when (view) {
                                LibView.GRID -> GridCard(r, id, Modifier.fillMaxWidth(), open, artFor(r.game), gameJobFor(r, jobs))
                                LibView.LIST -> ListCard(r, id, open, artFor(r.game), gameJobFor(r, jobs))
                                LibView.COMPACT -> CompactCard(r, id, open, gameJobFor(r, jobs))
                                else -> CoverCard(r, id, open, artFor(r.game), gameJobFor(r, jobs))
                            }
                        }
                    }
                    if (sort == LibSort.NAME) LetterRail(
                        letters = remember(shown) { shown.map { letterOf(it.game.name) }.distinct() },
                        onLetter = { c ->
                            val i = shown.indexOfFirst { letterOf(it.game.name) == c }
                            if (i >= 0) { jumpLetter = c; scrollToGame(i, "g:" + shown[i].game.key) }
                        },
                        onScrub = { scrubbing = it },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
                jumpLetter?.let { c ->
                    Box(
                        Modifier.align(Alignment.Center).size(96.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.9f), RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(c.toString(), style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
            HintBar(
                if (narrow) listOf("Start" to "Menu", "Y" to "Search", "X" to "View", "Select" to "Filters") else listOf(
                    "Start" to "Menu", "A" to "Open",
                    "L2/R2" to if (sort == LibSort.NAME) "Letter" else "Page",
                    "Y" to "Search",
                    "X" to "View & sort",
                    "Select" to "Filters",
                )
            )
        }
    }
}

private val greyPaint = androidx.compose.ui.graphics.Paint().apply {
    colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) })
}

/** Grey, dimmed drawing for a game the player doesn't own. */
fun Modifier.greyedOut(on: Boolean): Modifier = if (!on) this else this.alpha(0.55f).drawWithContent {
    drawIntoCanvas { c ->
        c.saveLayer(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size), greyPaint)
        drawContent()
        c.restore()
    }
}

/** Name for sorting: "The Witcher" files under W. */
private fun sortName(name: String) = name.lowercase().removePrefix("the ").trim()

/** The letter a game files under in name order: A–Z, or # for digits and symbols. */
private fun letterOf(name: String): Char {
    val c = sortName(name).firstOrNull()?.uppercaseChar() ?: '#'
    return if (c in 'A'..'Z') c else '#'
}

private fun LibView.icon() = when (this) {
    LibView.GRID -> Icons.Default.GridView
    LibView.LIST -> Icons.AutoMirrored.Filled.ViewList
    LibView.COMPACT -> Icons.Default.ViewHeadline
    LibView.COVERS -> Icons.Default.ViewComfy
    LibView.CAROUSEL -> Icons.Default.ViewCarousel
}

@Composable
private fun TabLabel(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Text(label, style = MaterialTheme.typography.titleSmall,
        color = if (selected) colors.onPrimary else colors.onSurface,
        modifier = Modifier.focusRing(shape).padding(3.dp).clip(shape)
            .background(if (selected) colors.primary else colors.surfaceVariant)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp))
}

/** A filter beside the store tabs: outlined, with a cross while it's on. */
@Composable
private fun ActiveFilter(label: String, on: Boolean, onClick: () -> Unit) {
    val ink = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.focusRing(RoundedCornerShape(20.dp)).padding(3.dp).clip(RoundedCornerShape(18.dp)).border(1.dp, ink, RoundedCornerShape(18.dp))
        .toggleable(on, role = androidx.compose.ui.semantics.Role.Checkbox) { onClick() }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = ink)
        if (on) Icon(Icons.Default.Close, null, Modifier.padding(start = 6.dp).size(14.dp), tint = ink)
    }
}

/** The Library before there's anything in it. */
@Composable
private fun EmptyLibrary(rail: Boolean, menu: () -> Unit, title: String, add: () -> Unit, discover: () -> Unit, consoles: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = if (rail) Dim.gutter else 16.dp)) { PageTitle(title, rail, menu) }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Outlined.GridOutline, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            Text("Your games show up here", style = MaterialTheme.typography.titleLarge)
            Text(
                "Games from the stores you connect, and the PC and console files you add. Then PortHub marks the ones that have a port.",
                Modifier.widthIn(max = 460.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            StartButtons(Modifier.widthIn(max = 460.dp), add, discover, first = Modifier.focusRequester(first))
            LinkText("See the console games with a port", onClick = consoles)
        }
        HintBar(listOf("Start" to "Menu", "A" to "Select"))
    }
}

@Composable
internal fun SearchField(value: String, onChange: (String) -> Unit, focus: FocusRequester, onClose: () -> Unit, modifier: Modifier, stays: Boolean = false) {
    Row(
        modifier.height(Dim.touch).focusRing(RoundedCornerShape(24.dp), width = 2.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(24.dp)).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            if (value.isEmpty()) Text("Search", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        // A search that stays on its page only has something to clear.
        if (!stays || value.isNotEmpty()) IconButton(onClick = onClose, modifier = Modifier.buttonRing().size(Dim.touch)) { Icon(Icons.Default.Close, if (stays) "Clear search" else "Close search", Modifier.size(18.dp)) }
    }
}

@Composable
private fun MenuTitle(text: String) = Text(
    text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
)

@Composable
private fun CheckItem(text: String, checked: Boolean, onClick: () -> Unit) = DropdownMenuItem(
    modifier = Modifier.focusTint(),
    text = { Text(text) },
    trailingIcon = { if (checked) Icon(Icons.Default.Check, null) },
    onClick = onClick,
)

/**
 * A–Z down the right edge when sorted by name: tap a letter, or drag along the strip to scrub through the alphabet
 * (L2/R2 on a controller). [onScrub] says when a finger goes down on it and lifts again.
 */
@Composable
private fun LetterRail(letters: List<Char>, onLetter: (Char) -> Unit, onScrub: (Boolean) -> Unit, modifier: Modifier) {
    var active by remember { mutableStateOf<Char?>(null) }
    val currentLetters by rememberUpdatedState(letters)
    Column(
        modifier.fillMaxHeight().width(40.dp).padding(vertical = 4.dp).focusProperties { canFocus = false }
            .background(
                if (active != null) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f) else Color.Transparent,
                RoundedCornerShape(20.dp),
            )
            .pointerInput(Unit) {
                // The finger's height picks the letter; a new letter jumps there straight away.
                fun pick(y: Float) {
                    val list = currentLetters
                    if (list.isEmpty()) return
                    val c = list[(y / size.height * list.size).toInt().coerceIn(0, list.lastIndex)]
                    if (c != active) { active = c; onLetter(c) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    onScrub(true)
                    pick(down.position.y)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        pick(change.position.y)
                    }
                    active = null
                    onScrub(false)
                }
            },
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        letters.forEach { c ->
            Text(
                c.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (c == active) FontWeight.Bold else FontWeight.Normal,
                color = if (c == active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Ties a card to the library's focus memory: reports when it's focused and takes focus when asked to. */
@Composable
private fun Modifier.gameFocus(id: String): Modifier {
    val fr = remember { FocusRequester() }
    val pending by LibraryFilters.pendingFocus
    LaunchedEffect(pending) {
        if (pending != id) return@LaunchedEffect
        // The card may not be laid out (or the window focused) yet: keep asking for a moment.
        for (attempt in 0 until 20) {
            delay(50)
            runCatching { fr.requestFocus() }
            if (LibraryFilters.focused.value == id) break
        }
        if (LibraryFilters.pendingFocus.value == id) LibraryFilters.pendingFocus.value = null
    }
    return this.focusRequester(fr).onFocusChanged {
        if (it.hasFocus) LibraryFilters.focused.value = id
        else if (LibraryFilters.focused.value == id) LibraryFilters.focused.value = null
    }
}

private fun infoLine(r: Shown): String = listOfNotNull(
    PortHubApp.services.ownership(r.game).takeIf { r.game.isUnowned },
    // Worked out from how the ports are set up, so it moves by itself when one is streamlined.
    r.row.level?.label,
    "Unverified".takeIf { r.row.installable.isNotEmpty() && r.row.installable.none { it.verified } },
    "${r.row.ports} ports".takeIf { r.row.ports > 1 },
).joinToString(" · ")

@Composable
private fun levelColor(r: Shown) =
    if (r.row.level == SetupLevel.ONE_CLICK) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

/** "Played today" / "Played 3 days ago". */
internal fun playedAgo(t: Long): String {
    val days = ((System.currentTimeMillis() - t) / 86_400_000L).toInt()
    return when {
        days <= 0 -> "Played today"
        days == 1 -> "Played yesterday"
        days < 30 -> "Played $days days ago"
        else -> "Played ${days / 30} mo ago"
    }
}

@Composable
private fun InstalledMark(modifier: Modifier = Modifier) {
    Icon(
        Icons.Default.CheckCircle, "Installed",
        tint = MaterialTheme.colorScheme.secondary,
        modifier = modifier.size(20.dp).background(Color(0xCC000000), CircleShape).padding(1.dp),
    )
}

/** Where an installed game's saves stand. Null for others, and until it's known. */
@Composable
private fun savesOf(r: Shown): dev.porthub.saves.SaveStatus? =
    if (!r.installed || r.game.isUnowned || r.game.store == Store.BACKUP) null
    else rememberSaveStatus(r.game, remember(r.row) { (r.row.installable + r.row.selfBuilt) }, cloud = false)

/** Installed, next to how its saves stand. */
@Composable
private fun Marks(saves: dev.porthub.saves.SaveStatus?, modifier: Modifier = Modifier) = Row(modifier, Arrangement.spacedBy(4.dp)) {
    if (saves != null) Icon(saves.icon, saves.label, Modifier.size(20.dp).background(Color(0xCC000000), CircleShape).padding(3.dp), tint = saves.color())
    InstalledMark()
}

@Composable
private fun GridCard(r: Shown, id: String, modifier: Modifier, open: (String, String) -> Unit, art: Art, job: dev.porthub.JobState?, showPlayed: Boolean = false) {
    val focused = LibraryFilters.focused.value == id
    val saves = savesOf(r)
    Card(
        onClick = { open(id, r.game.key) },
        modifier = modifier.gameFocus(id).focusRing(RoundedCornerShape(12.dp), scale = 1.03f).greyedOut(!r.game.isMine),
    ) {
        Box {
            Cover(r.game, art, Modifier.fillMaxWidth().aspectRatio(460f / 215f))
            StoreBadge(r.game.store, Modifier.padding(4.dp), r.game.badge)
            if (r.installed) Marks(saves, Modifier.align(Alignment.TopEnd).padding(4.dp))
            ModsBadge(r, Modifier.align(Alignment.BottomStart).padding(4.dp), job)
            JobStrip(r, Modifier.align(Alignment.BottomCenter), state = job)
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            CardTitle(r.game.name, focused, MaterialTheme.typography.titleSmall)
            Text(
                (if (showPlayed && r.played > 0) playedAgo(r.played) else saves?.label ?: infoLine(r)).ifEmpty { " " },
                style = MaterialTheme.typography.labelMedium,
                color = if (showPlayed) MaterialTheme.colorScheme.onSurfaceVariant else saves?.color() ?: levelColor(r),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ListCard(r: Shown, id: String, open: (String, String) -> Unit, art: Art, job: dev.porthub.JobState?) {
    val focused = LibraryFilters.focused.value == id
    val saves = savesOf(r)
    Card(
        onClick = { open(id, r.game.key) },
        modifier = Modifier.fillMaxWidth().gameFocus(id).focusRing(RoundedCornerShape(12.dp)).greyedOut(!r.game.isMine),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                Cover(r.game, art, Modifier.width(150.dp).aspectRatio(460f / 215f))
                if (r.installed) Marks(saves, Modifier.align(Alignment.TopEnd).padding(3.dp))
                JobStrip(r, Modifier.align(Alignment.BottomCenter), state = job)
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                CardTitle(r.game.name, focused, MaterialTheme.typography.titleSmall)
                Text(infoLine(r).ifEmpty { "No port yet" }, style = MaterialTheme.typography.labelMedium, color = levelColor(r), maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StoreBadge(r.game.store, label = r.game.badge)
                    ModsBadge(r, job = job)
                    if (saves != null) Text(saves.label, style = MaterialTheme.typography.labelMedium, color = saves.color(), maxLines = 1)
                    if (r.played > 0) Text(playedAgo(r.played), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun CompactCard(r: Shown, id: String, open: (String, String) -> Unit, job: dev.porthub.JobState?) {
    val focused = LibraryFilters.focused.value == id
    Row(
        Modifier.fillMaxWidth().height(40.dp).gameFocus(id).focusRing(RoundedCornerShape(8.dp), width = 2.dp)
            .clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface)
            .clickable { open(id, r.game.key) }.greyedOut(!r.game.isMine).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).background(levelDot(r), CircleShape))
        CardTitle(r.game.name, focused, MaterialTheme.typography.bodyLarge, Modifier.weight(1f))
        job?.let { JobInline(it) }
        savesOf(r)?.let { Icon(it.icon, it.label, Modifier.size(16.dp), tint = it.color()) }
        if (r.installed) Icon(Icons.Default.CheckCircle, "Installed", tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
        StoreBadge(r.game.store, label = r.game.badge, small = true)
    }
}

/**
 * The setup step running for [r] (download, APK install, data copy, ISO extract), or one that just failed, from the
 * jobs the game page starts. Finished ones are left out: the Installed mark says that.
 */
private fun gameJobFor(r: Shown, jobs: Map<String, dev.porthub.JobState>): dev.porthub.JobState? {
    val s = PortHubApp.services
    if (jobs.isEmpty()) return null
    val a = s.actions
    val keys = listOf(a.downloadKey(r.game)) +
        r.row.installable.flatMap { listOf(a.setupKey(it), a.apkKey(it), a.dataKey(it), a.isoKey(it)) }
    val found = keys.mapNotNull { jobs[it] }
    return found.firstOrNull { it.running } ?: found.firstOrNull { it.error != null }
}

/** A dark band over the bottom of a card's art with the setup step and a progress bar, while a setup runs. */
@Composable
private fun JobStrip(r: Shown, modifier: Modifier = Modifier, compact: Boolean = false, state: dev.porthub.JobState? = null) {
    val job = state ?: return
    val failed = !job.running
    Column(
        modifier.fillMaxWidth().background(Color(0xD9000000)).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            when {
                failed -> "Setup stopped"
                compact -> job.progress?.let { "${(it * 100).toInt()}%" } ?: "Setting up…"
                else -> job.message.ifBlank { job.label } + (job.progress?.let { " · ${(it * 100).toInt()}%" } ?: "")
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (failed) MaterialTheme.colorScheme.error else Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (!failed) {
            val p = job.progress
            if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(3.dp))
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
        }
    }
}

/** The compact-row version: a small spinner (or percent) beside the name. */
@Composable
private fun JobInline(job: dev.porthub.JobState) {
    if (!job.running) {
        Text("Stopped", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error, maxLines = 1)
        return
    }
    job.progress?.let { Text("${(it * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
}

/** A one-line game name: cut off with "…" normally, scrolling to show all of it on the card the D-pad is on. */
@Composable
private fun CardTitle(name: String, focused: Boolean, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) {
    Text(
        name, style = style, maxLines = 1,
        overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = if (focused) modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 600, repeatDelayMillis = 1500) else modifier,
    )
}

@Composable
private fun levelDot(r: Shown) = when (r.row.level) {
    SetupLevel.ONE_CLICK -> MaterialTheme.colorScheme.primary
    SetupLevel.SEMI_AUTO -> Color(0xFFE0B040)
    SetupLevel.MANUAL -> Color(0xFFB07AE0)
    null -> Color(0xFF55606E)
}

@Composable
private fun CoverCard(r: Shown, id: String, open: (String, String) -> Unit, art: Art, job: dev.porthub.JobState?) {
    val focused = LibraryFilters.focused.value == id
    val saves = savesOf(r)
    Column(
        Modifier.gameFocus(id).focusRing(RoundedCornerShape(10.dp), scale = 1.04f)
            .clip(RoundedCornerShape(10.dp)).clickable { open(id, r.game.key) }.greyedOut(!r.game.isMine),
    ) {
        Box {
            PortraitCover(r.game, art, Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)))
            StoreBadge(r.game.store, Modifier.padding(4.dp), r.game.badge, small = true)
            if (r.installed) Marks(saves, Modifier.align(Alignment.TopEnd).padding(4.dp))
            ModsBadge(r, Modifier.align(Alignment.BottomStart).padding(4.dp), job)
            JobStrip(r, Modifier.align(Alignment.BottomCenter), compact = true, state = job)
        }
        CardTitle(r.game.name, focused, MaterialTheme.typography.labelLarge, Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
        Text(saves?.label ?: r.row.level?.label ?: " ", style = MaterialTheme.typography.labelMedium, color = saves?.color() ?: levelColor(r), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp))
    }
}

/**
 * The whole image, never cropped, whatever its shape. Where it nearly fills the space, a blurred close-up of itself goes
 * behind it instead of empty bars.
 */
@Composable
private fun FittedArt(model: String, bg: Brush, modifier: Modifier, onError: () -> Unit = {}) = BoxWithConstraints(modifier.background(bg)) {
    var art by remember(model) { mutableStateOf(0f) }
    val box = if (maxHeight.value > 0f) maxWidth / maxHeight else 0f
    // Within a few percent, filling the space trims a sliver nobody misses; bars that thin would look like a mistake.
    val fills = art > 0f && box > 0f && art / box in 0.96f..1.04f
    val ctx = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val wPx = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
    val hPx = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
    val request = remember(model, wPx, hPx) { coil.request.ImageRequest.Builder(ctx).data(model).size(wPx, hPx).build() }
    val blurOn by LibraryFilters.blur
    // Only shapes close to the space get a blurred close-up; a wide picture in a tall space gets the solid colour.
    if (blurOn && android.os.Build.VERSION.SDK_INT >= 31 && art > 0f && box > 0f && art / box in 0.6f..1.7f && !fills) {
        // Decode a small copy for the backdrop: blurring a full-size bitmap per card made scrolling hitch.
        val small = remember(model, wPx, hPx) {
            coil.request.ImageRequest.Builder(ctx).data(model)
                .size((wPx / 4).coerceAtLeast(1), (hPx / 4).coerceAtLeast(1)).build()
        }
        AsyncImage(small, null, Modifier.fillMaxSize().blur(16.dp).alpha(0.55f), contentScale = ContentScale.Crop)
    }
    AsyncImage(
        request, null, Modifier.fillMaxSize(), contentScale = if (fills) ContentScale.Crop else ContentScale.Fit, onError = { onError() },
        onSuccess = { val d = it.result.drawable; if (d.intrinsicHeight > 0) art = d.intrinsicWidth.toFloat() / d.intrinsicHeight },
    )
}

/** The game's pictures ([dev.porthub.store.Artwork]); a best guess until they've been looked up. */
@Composable
internal fun artOf(game: LibraryGame): Art {
    val found = PortHubApp.services.art.found
    val first = remember(game.key) { found.value[game.key] }
    val known by remember(game.key) { found.map { it[game.key] }.distinctUntilChanged() }.collectAsStateWithLifecycle(first)
    return known ?: remember(game) { Artwork.guess(game) }
}

private val ArtBack = Color(0xFF111016)

/** The first of [urls] that loads, or the game's name on a coloured panel when none does. */
@Composable
private fun GameArt(game: LibraryGame, urls: List<String>, modifier: Modifier) {
    var at by remember(urls) { mutableStateOf(0) }
    // Dark behind art that doesn't fill its place, or that's missing: a hint of the console's colour, or of PortHub's.
    val bg = remember(game.meta["system"]) {
        val tint = Color(Systems.get(game.meta["system"])?.color ?: 0xFF6B4FA0)
        Brush.verticalGradient(listOf(lerp(ArtBack, tint, 0.32f), ArtBack))
    }
    urls.getOrNull(at)?.let { url ->
        FittedArt(url, bg, modifier) { at++ }
        return
    }
    BoxWithConstraints(modifier.background(bg), contentAlignment = Alignment.Center) {
        // Too narrow for words: the name is next to it anyway.
        if (maxWidth < 72.dp) Text(game.name.take(1), color = Color.White, style = MaterialTheme.typography.headlineSmall)
        else Text(game.name, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall,
            maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
    }
}

/** Box art, 2:3. */
@Composable
fun PortraitCover(game: LibraryGame, modifier: Modifier = Modifier) {
    val art = artOf(game)
    // Steam's stand-in for missing box art is the header between grey blurs. The header itself, on the dark card, looks better.
    GameArt(game, art.tall.filterNot(Artwork::padded).ifEmpty { art.header }, modifier)
}

/** Box art from an art map the caller already collected (one subscription for the whole list, not per card). */
@Composable
fun PortraitCover(game: LibraryGame, art: Art, modifier: Modifier = Modifier) = GameArt(game, art.tall, modifier)

/** The store's 16:9 picture with the game's name in it. */
@Composable
internal fun StoreArt(game: LibraryGame, modifier: Modifier = Modifier) = GameArt(game, artOf(game).wide, modifier)

/** Very wide art. */
@Composable
internal fun WideCover(game: LibraryGame, modifier: Modifier = Modifier) = GameArt(game, artOf(game).hero, modifier)

/** The store header. */
@Composable
fun Cover(game: LibraryGame, modifier: Modifier = Modifier) = GameArt(game, artOf(game).header, modifier)

/** The store header from an art map the caller already collected. */
@Composable
fun Cover(game: LibraryGame, art: Art, modifier: Modifier = Modifier) = GameArt(game, art.header, modifier)

/** Big art for the game the D-pad is on, with a strip of games along the bottom. */
@Composable
private fun Carousel(shown: List<Shown>, state: LazyListState, summary: String, open: (String, String) -> Unit, jobs: Map<String, dev.porthub.JobState>, artFound: Map<String, Art>) {
    val focused by LibraryFilters.focused
    val current = shown.firstOrNull { "g:" + it.game.key == focused } ?: shown.first()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stripHeight = (maxHeight * 0.3f).coerceIn(110.dp, 170.dp)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AsyncImage(
                    model = (artFound[current.game.key] ?: Artwork.guess(current.game)).header.firstOrNull(), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().greyedOut(!current.game.isMine),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.horizontalGradient(0f to Color(0xF0101418), 0.55f to Color(0x80101418), 1f to Color(0x00101418))
                    )
                )
                Column(Modifier.align(Alignment.BottomStart).padding(20.dp).fillMaxWidth(0.55f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StoreBadge(current.game.store, label = current.game.badge)
                    Text(current.game.name, style = MaterialTheme.typography.headlineSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, color = Color.White)
                    Text(infoLine(current).ifEmpty { "No port yet" }, style = MaterialTheme.typography.bodyMedium, color = levelColor(current))
                    Text(
                        listOfNotNull("Installed".takeIf { current.installed }, savesOf(current)?.label, current.played.takeIf { it > 0 }?.let { playedAgo(it) }, summary)
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFFB6C2CF), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            LazyRow(
                state = state,
                modifier = Modifier.fillMaxWidth().height(stripHeight),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(shown, key = { _, r -> "g:" + r.game.key }) { _, r ->
                    val id = "g:" + r.game.key
                    Card(
                        onClick = { open(id, r.game.key) },
                        modifier = Modifier.fillMaxHeight().aspectRatio(460f / 215f).gameFocus(id)
                            .focusRing(RoundedCornerShape(12.dp), scale = 1.05f).greyedOut(!r.game.isMine),
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            Cover(r.game, artFound[r.game.key] ?: Artwork.guess(r.game), Modifier.fillMaxSize())
                            StoreBadge(r.game.store, Modifier.padding(4.dp), r.game.badge, small = true)
                            if (r.installed) Marks(savesOf(r), Modifier.align(Alignment.TopEnd).padding(4.dp))
                            ModsBadge(r, Modifier.align(Alignment.BottomStart).padding(4.dp), gameJobFor(r, jobs))
                            JobStrip(r, Modifier.align(Alignment.BottomCenter), state = gameJobFor(r, jobs))
                        }
                    }
                }
            }
        }
    }
}

/** On a game with mod support. A running job's strip takes its place on the cover. */
@Composable
private fun ModsBadge(r: Shown, modifier: Modifier = Modifier, job: dev.porthub.JobState? = null) {
    if (!r.row.mods || job != null) return
    Text(
        "Mod support",
        style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp),
        fontWeight = FontWeight.SemiBold,
        color = Color(0xFF06283D),
        maxLines = 1,
        modifier = modifier.background(ModsInk, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

@Composable
fun StoreBadge(store: Store, modifier: Modifier = Modifier, label: String = store.label, small: Boolean = false) {
    val color = when (store) {
        Store.STEAM -> Color(0xFF1B2838)
        Store.GOG -> Color(0xFF6C2BD9)
        Store.EPIC -> Color(0xFF2A2A2A)
        Store.BACKUP -> Color(0xFF00695C)
    }
    Text(
        label,
        style = if (small) MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp) else MaterialTheme.typography.labelSmall,
        fontWeight = if (small) FontWeight.SemiBold else null,
        color = Color.White,
        maxLines = 1,
        modifier = modifier.background(color, RoundedCornerShape(4.dp))
            .padding(horizontal = if (small) 4.dp else 6.dp, vertical = if (small) 1.dp else 2.dp),
    )
}
