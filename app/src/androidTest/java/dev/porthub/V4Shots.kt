package dev.porthub

import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.porthub.ports.Recipe
import dev.porthub.setup.SetupRecord
import dev.porthub.setup.SetupStages
import dev.porthub.setup.SetupStep
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.ui.ActivityScreen
import dev.porthub.ui.Cover
import dev.porthub.ui.HomeScreen
import dev.porthub.ui.LaunchLayout
import dev.porthub.ui.LibRow
import dev.porthub.ui.LinkText
import dev.porthub.ui.ManageGame
import dev.porthub.ui.PanelBody
import dev.porthub.ui.PanelColors
import dev.porthub.ui.PrimaryButton
import dev.porthub.ui.SetupChecklist
import dev.porthub.ui.SetupStageContent
import dev.porthub.ui.Shown
import dev.porthub.ui.StatusLine
import dev.porthub.ui.Task
import dev.porthub.ui.Tasks

/** The V4 design's screens with made-up data: `-e panel v4-play|v4-new|v4-setup|v4-checklist|v4-manage|v4-activity|v4-home` */
private fun art(id: Int) = "https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/$id/header.jpg"
private fun game(id: Int, name: String) = LibraryGame(Store.STEAM, "$id", name, art(id))
private val darkwood = game(274520, "Darkwood")

private val tasks = Tasks(
    listOf(
        Task("Darkwood", "Build the app", darkwood, "Step 4 of 6", 0.68f, true, "Converting shaders", running = true, cancel = {}),
        Task("Risk of Rain 2", "Download game files", game(632360, "Risk of Rain 2"), "Step 2 of 5", 0.36f, true, "1.4 of 3.9 GB · 8.4 MiB/s", running = true, cancel = {}),
    ),
    listOf(Task("TUNIC", "Confirm the install in Android's dialog", game(553420, "TUNIC"))),
    listOf(Task("Hades II", "Installation complete", game(1145350, "Hades II"), play = {})),
)

@Composable
internal fun V4Shot(name: String) {
    val s = PortHubApp.services
    fun recipe(id: String): Recipe = s.recipes.all.first { it.id == id }
    val unity = recipe("darkwood-unity")
    val view = SetupStages.view(
        unity, SetupRecord(unity.id, darkwood.key, "Darkwood", SetupStep.BUILD, ran = listOf(SetupStep.PREFLIGHT, SetupStep.BUILD)),
        JobState("x", cancellable = true), JobState("y", 0.4f, "Converting shaders"),
    )!!
    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = androidx.compose.material3.MaterialTheme.colorScheme.background) { when (name) {
        "play" -> Page(darkwood, "Ready to play" to PanelColors.good, unity) { PrimaryButton("Play", icon = androidx.compose.material.icons.Icons.Outlined.PlayCircle) {} }
        "new" -> Page(darkwood, null, unity) { dev.porthub.ui.LevelPill(dev.porthub.ports.SetupLevel.ONE_CLICK); PrimaryButton("Set up game") {} }
        "setup" -> Page(darkwood, null, unity) { SetupStageContent(view, onChecklist = {}, onPause = {}, onMobile = null) {} }
        "checklist" -> Column(Modifier.fillMaxSize().padding(20.dp)) { SetupChecklist(view, "Darkwood") }
        "manage" -> PanelBody { ManageGame(true, "Add to home screen", "Removes the app", "Not ready yet. Set up again, in Port details, gets the newest files.", null, onFavourite = {}, onHome = {}, onReport = {}, onUninstall = {}, onClose = {}) }
        "activity" -> ActivityScreen(tasks, false, {}, {}) {}
        "settings" -> dev.porthub.ui.SettingsScreen(false, {}, {}, {})
        "setdevice" -> dev.porthub.ui.SettingsScreen(false, {}, {}, {}, dev.porthub.ui.SettingsPage.DEVICE)
        "setlibrary" -> dev.porthub.ui.SettingsScreen(false, {}, {}, {}, dev.porthub.ui.SettingsPage.LIBRARY)
        "setstorage" -> dev.porthub.ui.SettingsScreen(false, {}, {}, {}, dev.porthub.ui.SettingsPage.STORAGE)
        "discover", "homefull" -> {
            val now = System.currentTimeMillis()
            fun row(g: LibraryGame, here: Boolean, at: Long) = Shown(LibRow(g, 1, 1, dev.porthub.ports.SetupLevel.ONE_CLICK, installable = listOf(unity)), here, if (here) at else 0, at)
            val here = name == "homefull"
            val games = listOf(
                row(darkwood, here, now), row(game(1145350, "Hades II"), here, 5), row(game(553420, "TUNIC"), here, 4), row(game(311690, "Enter the Gungeon"), here, 3),
                row(game(858710, "Gravity Circuit"), here, 2), row(game(1353230, "Bomb Rush Cyberfunk"), here, 1),
            )
            val config = androidx.compose.ui.platform.LocalConfiguration.current
            val rail = config.screenWidthDp > config.screenHeightDp
            dev.porthub.ui.HubLayout(rail, false, if (here) "Home" else "Discover", 0, androidx.compose.ui.focus.FocusRequester(), {}, {}, {}) {
                if (!here) dev.porthub.ui.DiscoverScreen(games, rail, {}) {}
                else Column(Modifier.padding(horizontal = 24.dp)) {
                    dev.porthub.ui.HeroContent(darkwood, now - 90_000_000, "Play", rail, Modifier, {}) {}
                    Text("Installed games", Modifier.padding(vertical = 8.dp))
                    androidx.compose.foundation.layout.Row { games.drop(1).take(4).forEach { dev.porthub.ui.ShelfCover(it.game, dev.porthub.ui.coverWidth(rail), false, Modifier) {} } }
                }
            }
        }
        "home" -> Box(Modifier.fillMaxSize()) {
            val now = System.currentTimeMillis()
            fun row(g: LibraryGame, played: Long) = Shown(LibRow(g, 1, 1, installable = listOf(unity)), true, played, 0)
            HomeScreen(
                listOf(row(darkwood, now), row(game(1145350, "Hades II"), 5), row(game(553420, "TUNIC"), 4), row(game(311690, "Enter the Gungeon"), 3)),
                false, true, {}, tasks, {}, {}, {}, {}, {},
            )
        }
        "hub" -> dev.porthub.ui.HubLayout(true, false, "Home", 3, androidx.compose.ui.focus.FocusRequester(), {}, {}, {}) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                dev.porthub.ui.HeroContent(darkwood, System.currentTimeMillis(), "Play", true, Modifier, {}) {}
                dev.porthub.ui.LinkCard("Activity", tasks.summary, Modifier.padding(top = 12.dp)) {}
            }
        }
        "app" -> {
            var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
            var home by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
            val key = open
            if (key == null) dev.porthub.ui.LibraryScreen(home, { home = it }, { open = it }, {}) else dev.porthub.ui.GameScreen(key, s.actions, { open = null }) { open = it }
        }
        "owned", "owned-pop" -> {
            // Two ports, not set up, as if the player had it on Steam.
            androidx.compose.runtime.remember {
                val field = s.steam.javaClass.getDeclaredField("_library").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (field.get(s.steam) as kotlinx.coroutines.flow.MutableStateFlow<List<dev.porthub.steam.OwnedGame>>).value =
                    listOf(dev.porthub.steam.OwnedGame(504230, "Celeste", null, null, listOf("public")), dev.porthub.steam.OwnedGame(13600, "Prince of Persia: The Sands of Time", null, null, listOf("public")))
            }
            var key by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(if (name == "owned") "STEAM:504230" else "STEAM:13600") }
            androidx.compose.runtime.key(key) { dev.porthub.ui.GameScreen(key, s.actions, {}) { key = it } }
        }
        else -> Text("No such screen: $name")
    } }
}

/** The first screen as GameScreen puts it together. */
@Composable
private fun Page(game: LibraryGame, status: Pair<String, androidx.compose.ui.graphics.Color>?, recipe: Recipe, action: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().padding(top = 80.dp, bottom = 40.dp)) {
        LaunchLayout({ dev.porthub.ui.StoreArt(game, it) }, game.name, status, "Steam · Unity player · ${recipe.name}", dev.porthub.ui.GamePage.LAUNCH, {}, false, action) {
            dev.porthub.ui.RowCard(listOf(
                { dev.porthub.ui.CompatibilityRow(recipe) },
                { dev.porthub.ui.IconRow(androidx.compose.material.icons.Icons.Outlined.Cloud, "Steam Cloud", "Manual sync available") {} },
                { dev.porthub.ui.IconRow(androidx.compose.material.icons.Icons.Outlined.Inventory2, "Installed port", recipe.name + " · 1-Click Setup") {} },
            ))
        }
    }
