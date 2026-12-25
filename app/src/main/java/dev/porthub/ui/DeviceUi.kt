package dev.porthub.ui

import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.Icons
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.StartScreen
import dev.porthub.device.CompatibilityResolver
import dev.porthub.device.DeviceProfile
import dev.porthub.device.Fit
import dev.porthub.ports.Recipe
import kotlinx.coroutines.launch

/** What's known about the device, as label and value. [only]: which labels. */
@Composable
private fun DeviceRows(p: DeviceProfile, only: Set<String>? = null) {
    val unknown = if (p.probed) "Not known" else "Checking…"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(
            "Device" to listOf(p.manufacturer, p.model).filter { it != "unknown" }.joinToString(" "),
            "Android" to CompatibilityResolver.androidName(p.sdk),
            "Processor" to listOfNotNull(CompatibilityResolver.cpuName(p.abis.firstOrNull().orEmpty()), p.soc).joinToString(", "),
            "Graphics" to (p.gpu ?: unknown),
            "Vulkan" to (if (p.vulkan == DeviceProfile.NONE) "Not available" else p.vulkan ?: unknown),
            "OpenGL ES" to (p.gles ?: unknown),
            "Memory" to (p.ramMb?.let { "%.1f GB".format(it / 1024f) } ?: unknown),
            "Screen" to (p.screen ?: unknown),
        ).filter { only == null || it.first in only }.forEach { (label, value) ->
            Row {
                Text(label, Modifier.widthIn(min = 110.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Settings, Your device: what PortHub found, to look at or to copy into a report. */
@Composable
internal fun DevicePage() {
    val device = PortHubApp.services.device
    val profile by device.profile.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var scanning by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(16.dp)) { DeviceRows(profile) }
    FlatRow("Copy the hardware report", if (copied) "Copied" else "For a bug report. It stays on this device until you paste it") { clipboard.setText(AnnotatedString(device.report())); copied = true }
    FlatRow(if (scanning) "Checking" else "Check the hardware again", enabled = !scanning) {
        scanning = true
        scope.launch { try { device.rescan() } finally { scanning = false } }
    }
}

/** Settings, Device compatibility. */
@Composable
internal fun CompatibilityPage() {
    val device = PortHubApp.services.device
    WarningsSwitch()
    FlatRow("Run the first setup again", "Your games and accounts stay") { device.setupPage = 0; device.guideRequested.value = true }
}

/** "Snapdragon / Adreno 650 / Android 13" for the card at the top of Settings. */
@Composable
internal fun deviceLine(): String {
    val profile by PortHubApp.services.device.profile.collectAsStateWithLifecycle()
    return listOfNotNull(
        profile.model.takeIf { it != "unknown" }, "Android " + CompatibilityResolver.androidName(profile.sdk), CompatibilityResolver.cpuName(profile.abis.firstOrNull().orEmpty()),
    ).joinToString(" · ")
}

/** "Android's own", or the driver chosen for every game that can use one. */
@Composable
internal fun driverLine(again: Any?): String {
    val registry = PortHubApp.services.drivers
    val drivers by registry.installed.collectAsStateWithLifecycle()
    return remember(drivers, again) { registry.find(registry.global)?.name ?: "Android's own driver" }
}

@Composable
private fun WarningsSwitch() {
    val device = PortHubApp.services.device
    var on by remember { mutableStateOf(device.warnings) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Warn me about games that may not work here", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Asked once, before anything is downloaded. Games that can't work are always stopped.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(on, { on = it; device.warnings = it }, Modifier.focusRing())
    }
}

/** The Overview's first row: the verdict, opening what's known about the device behind it. */
@Composable
internal fun CompatibilityRow(recipe: Recipe, onTell: (() -> Unit)? = null) {
    val device = PortHubApp.services.device
    val profile by device.profile.collectAsStateWithLifecycle()
    val fit = remember(recipe, profile) { device.check(recipe) }
    var open by remember { mutableStateOf(false) }
    IconRow(
        if (fit.fit == Fit.LIMITED || fit.fit == Fit.BLOCKED) Icons.Outlined.ErrorOutline else Icons.Outlined.VerifiedUser, fit.fit.label,
        // Meeting the requirements isn't the same as somebody having played it.
        when (fit.fit) {
            Fit.TESTED -> "PortHub set it up and played it"
            Fit.MEETS -> "Not played on this model yet"
            Fit.LIMITED, Fit.BLOCKED -> "See why"
            Fit.UNKNOWN -> "Its port doesn't say what it needs"
        },
        tint = fit.fit.color(),
    ) { open = true }
    if (open) PanelDialog({ open = false }) {
        Text("Compatibility", style = MaterialTheme.typography.titleLarge)
        Text(fit.fit.label)
        (fit.blocks + fit.advice).forEach { Text(it, color = if (fit.fit == Fit.BLOCKED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary) }
        dev.porthub.device.RuntimeResolver.engine(recipe)?.let { Text("Runs on $it", color = PanelColors.subtle) }
        PlayerWords(recipe, onTell?.let { tell -> { open = false; tell() } })
        DeviceRows(profile)
        PanelButton("Close", { open = false })
    }
}

@Composable
internal fun Fit.color() = when (this) {
    Fit.TESTED, Fit.MEETS -> PanelColors.good
    Fit.LIMITED -> MaterialTheme.colorScheme.tertiary
    Fit.BLOCKED -> MaterialTheme.colorScheme.error
    Fit.UNKNOWN -> PanelColors.subtle
}

/** The first-run guide's answer in plain words. */
@Composable
private fun Assessment(profile: DeviceProfile) {
    val s = PortHubApp.services
    val verdict = remember(profile) {
        s.recipes.all.filter { it.unavailable == null && it.backup == null && it.steamAppIds.isNotEmpty() }.groupBy { it.steamAppIds.first() }.values
            // The games Discover lists. One with several ports counts once, with the port that fits best.
            .map { ports -> ports.map { s.device.check(it).fit }.minBy { BEST.indexOf(it) } }.let(dev.porthub.device.DeviceVerdict::of)
    }
    Row(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Icon(if (verdict.good) Icons.Outlined.VerifiedUser else Icons.Outlined.ErrorOutline, null, tint = if (verdict.good) PanelColors.good else MaterialTheme.colorScheme.tertiary)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (profile.probed) verdict.title else "Checking your device", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            FitBar(verdict)
            Text("Of the ${verdict.all} PC games PortHub can set up:", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            Tally(verdict.fine, "meet the requirements", PanelColors.good)
            Tally(verdict.doubtful, "may have performance problems", MaterialTheme.colorScheme.tertiary)
            Tally(verdict.blocked, "don't meet the requirements", MaterialTheme.colorScheme.error)
            Text("That's from what each port asks for, not from playing it here. A game's page says more, before anything is downloaded.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        }
    }
}

/** The games by how they fit, as one bar. */
@Composable
private fun FitBar(v: dev.porthub.device.DeviceVerdict) = Row(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), Arrangement.spacedBy(2.dp)) {
    for ((n, color) in listOf(v.fine to PanelColors.good, v.doubtful to MaterialTheme.colorScheme.tertiary, v.blocked to MaterialTheme.colorScheme.error)) if (n > 0) Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(color))
}

@Composable
private fun Tally(count: Int, text: String, color: Color) {
    if (count > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$count", Modifier.widthIn(min = 28.dp), style = MaterialTheme.typography.titleMedium, color = color)
        Text(text)
    }
}

private val BEST = listOf(Fit.TESTED, Fit.MEETS, Fit.UNKNOWN, Fit.LIMITED, Fit.BLOCKED)

/** Home, once, for players who used PortHub before it had the first-run guide. */
@Composable
internal fun DeviceBanner() {
    val device = PortHubApp.services.device
    var show by remember { mutableStateOf(!device.setupDone) }
    if (!show) return
    val profile by device.profile.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("PortHub now checks what your device can run", fontWeight = FontWeight.SemiBold)
                Text(
                    "${profile.model}${profile.gpu?.let { ", $it" } ?: ""}. Each game page says if it fits. Details are in Settings.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { device.setupDone = true; show = false }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) { Text("OK") }
        }
    }
}

/**
 * The first-run guide: three pages, each skippable. Closing PortHub part-way carries on from the same page next time. Upright, a page
 * fills the screen: what it says is at the top, and everything to press is at the bottom, where a thumb reaches.
 */
@Composable
internal fun DeviceSetupScreen(onDone: (StartScreen.After) -> Unit) {
    val device = PortHubApp.services.device
    val profile by device.profile.collectAsStateWithLifecycle()
    val again = remember { device.setupDone }
    // Somebody who opens it again from Settings has added games before.
    val last = if (again) LAST_PAGE - 1 else LAST_PAGE
    var page by remember { mutableIntStateOf(device.setupPage.coerceIn(0, last)) }
    var guide by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val next = remember { FocusRequester() }
    fun go(to: Int) { page = to; device.setupPage = to }
    fun finish(how: StartScreen.After = StartScreen.After.SKIP) { device.setupDone = true; device.setupPage = 0; onDone(how) }
    BackHandler(enabled = page > 0) { go(page - 1) }
    LaunchedEffect(page) { runCatching { next.requestFocus() } }
    val title = listOf("Welcome to PortHub", "Your device", "Where are your games?")[page]

    Surface(color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth > maxHeight
            Column(Modifier.widthIn(max = if (wide) 1000.dp else 640.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                ThinBar((page + 1f) / (last + 1))
                BoxWithConstraints(Modifier.weight(1f).padding(top = 12.dp)) {
                    val room = maxHeight
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room), Arrangement.SpaceBetween) {
                        when (page) {
                            0 -> Welcome(wide, room)
                            1 -> {
                                Text(title, Modifier.padding(top = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
                                val hardware: @Composable () -> Unit = { Hardware(profile) }
                                val settings: @Composable () -> Unit = {
                                    Column(Modifier.background(PanelColors.panel, Corner).padding(16.dp)) { WarningsSwitch() }
                                    InfoPanel("Nothing to allow yet", "Android asks before PortHub may install a port or reach a game's folder. PortHub only asks for that when a game you set up needs it.")
                                }
                                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) { Assessment(profile); hardware() }
                                    Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) { settings() }
                                } else {
                                    Assessment(profile)
                                    Column(Modifier.padding(vertical = 12.dp)) { hardware() }
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { settings() }
                                }
                                Spacer(Modifier.height(12.dp))
                            }
                            else -> {
                                Column(Modifier.padding(top = 4.dp, bottom = 16.dp), Arrangement.spacedBy(6.dp)) {
                                    Text(title, style = MaterialTheme.typography.headlineMedium)
                                    Text("Choose where to start. You can add more from the others later.", color = PanelColors.subtle)
                                }
                                if (!wide) Emblem(Modifier.fillMaxWidth().height((room * 0.33f).coerceAtMost(300.dp)))
                                Column(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
                                    AddRoutes(wide, next, { finish(StartScreen.After.STORES) }, { finish(StartScreen.After.FILES) }, { finish(StartScreen.After.CONSOLE) })
                                    IconRow(Icons.Outlined.Computer, "Games still on your computer?", "Learn how to transfer them.", tint = MaterialTheme.colorScheme.primary) { guide = true }
                                    Promise("No account is required to import your own files.")
                                }
                            }
                        }
                    }
                }
                val back: @Composable () -> Unit = { if (page > 0) TextButton(onClick = { go(page - 1) }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) { Text("Back", color = Color.White) } }
                val skip: @Composable () -> Unit = { if (!again) TextButton(onClick = { finish() }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) { Text("Skip", color = Color.White) } }
                val main: @Composable (Modifier) -> Unit = { m ->
                    if (page == LAST_PAGE) SecondaryButton("Browse supported games first", m) { finish(StartScreen.After.BROWSE) }
                    else PrimaryButton(if (page == 0) "Get started" else if (page == last) "Done" else "Continue", m.focusRequester(next)) { if (page < last) go(page + 1) else finish() }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    back(); skip()
                    main(Modifier.weight(1f))
                } else {
                    main(Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth().heightIn(min = Dim.touch), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Box { back() }
                        Text("${page + 1} of ${last + 1}", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                        Box { skip() }
                    }
                }
            }
        }
    }
    if (guide) TransferSheet({ guide = false; finish(StartScreen.After.FILES) }) { guide = false }
}

/** The controller over the dotted planet. */
@Composable
internal fun Emblem(modifier: Modifier, words: @Composable () -> Unit = {}) = Box(modifier.clip(RoundedCornerShape(16.dp)).background(PanelColors.panel), Alignment.Center) {
    Orbit(Modifier.matchParentSize())
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(dev.porthub.R.drawable.porthub_mark), null, Modifier.width(168.dp).aspectRatio(1.6f), contentScale = androidx.compose.ui.layout.ContentScale.Fit,
        )
        words()
    }
}

/** What PortHub is, and what comes next. */
@Composable
private fun Welcome(wide: Boolean, room: androidx.compose.ui.unit.Dp) {
    val art: @Composable (Modifier) -> Unit = { Emblem(it) { Wordmark(200) } }
    val points: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(18.dp)) {
            Text("Play your PC and console games on Android", style = MaterialTheme.typography.headlineMedium)
            Point(Icons.Outlined.VerifiedUser, "See what runs here", "PortHub checks this device first, so you know before you download a game. The results stay on it.")
            Point(Icons.Outlined.FolderOpen, "Bring games you own", "From Steam, GOG or Epic, or from files you already have.")
            Point(Icons.Outlined.SportsEsports, "Set up and play", "PortHub finds the Android port and puts the game's files in place.")
        }
    }
    if (wide) Row(Modifier.padding(bottom = 12.dp).heightIn(min = room - 12.dp), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
        art(Modifier.weight(0.45f).height((room - 12.dp).coerceIn(160.dp, 420.dp)))
        points(Modifier.weight(0.55f))
    } else {
        art(Modifier.fillMaxWidth().height((room * 0.46f).coerceIn(200.dp, 420.dp)))
        points(Modifier.padding(vertical = 20.dp))
    }
}

@Composable
private fun Point(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    IconTile(icon)
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    }
}

/** The device in four lines, and everything PortHub knows on a press. */
@Composable
private fun Hardware(profile: DeviceProfile) {
    var all by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
        DeviceRows(profile, if (all) null else setOf("Device", "Android", "Graphics", "Memory"))
        LinkText(if (all) "Show less" else "Show technical details", Modifier.offset(x = (-8).dp), arrow = false) { all = !all }
    }
}

private const val LAST_PAGE = 2
