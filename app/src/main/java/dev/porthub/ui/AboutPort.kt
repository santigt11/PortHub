package dev.porthub.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material.icons.outlined.Shop
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.device.CompatibilityResolver
import dev.porthub.device.Fit
import dev.porthub.ports.CatalogPort
import dev.porthub.ports.PortNames
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.store.Systems

private const val CATALOG = "https://openportsgames.com/"

private fun Context.openPage(url: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

/** One row of facts: its name, then words or logos. */
private class Fact(val label: String, val value: String = "", val mark: (@Composable () -> Unit)? = null)

/** Names on the left, values on the right, a thin line between rows. Flat: the card around it is frame enough. */
@Composable
private fun Facts(facts: List<Fact>) = Column {
    facts.forEachIndexed { i, f ->
        if (i > 0) HorizontalDivider(color = PanelColors.line)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(vertical = 6.dp).semantics(mergeDescendants = true) {},
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            FitText(f.label, Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Row(Modifier.weight(0.58f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                f.mark?.invoke()
                if (f.value.isNotEmpty()) FitText(f.value, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            }
        }
    }
}

/** What the port needs and whether this device has it. Only what's known is listed. */
@Composable
internal fun CompatibilityCard(game: LibraryGame, recipe: Recipe) {
    val device = PortHubApp.services.device
    val profile by device.profile.collectAsStateWithLifecycle()
    val fit = remember(recipe, profile) { device.check(recipe) }
    val (word, color) = when (fit.fit) {
        Fit.TESTED -> "Tested" to PanelColors.good
        Fit.MEETS -> "Compatible" to PanelColors.good
        Fit.LIMITED -> "May not work" to MaterialTheme.colorScheme.tertiary
        Fit.UNKNOWN -> "Not known" to PanelColors.subtle
        Fit.BLOCKED -> "Can't run it" to MaterialTheme.colorScheme.error
    }
    val needs = device.rules.ports[recipe.id]?.takeIf { recipe.apk.repo != null }
    val byHand = device.rules.needs.filter { it.recipe == recipe.id }
    val graphics = listOfNotNull(
        (needs?.gles ?: byHand.firstNotNullOfOrNull { it.gles })?.let { "OpenGL ES $it" },
        (needs?.vulkan ?: byHand.firstNotNullOfOrNull { it.vulkan })?.let { "Vulkan $it" },
    ).joinToString(", ")
    SectionCard("Compatibility", Icons.Outlined.Monitor) {
        Facts(listOfNotNull(
            Fact("Runs on") { RunnerMark(recipe) },
            when {
                recipe.gameIncluded -> Fact("Game files", "In the port's app")
                !recipe.needsGameFiles && game.store != Store.BACKUP -> Fact("Game files", "Fetched by the port")
                else -> Fact("Game files") { SourceMarks(game, recipe) }
            },
            needs?.minSdk?.let(::androidVersion)?.let { Fact("Android", "$it or newer") },
            needs?.let { n ->
                val arm = n.abis.filter { it.startsWith("arm") }.ifEmpty { n.abis }
                Fact("Processor", if (arm.isEmpty()) "Any" else arm.map(CompatibilityResolver::cpuName).distinct().joinToString(", "))
            },
            graphics.takeIf { it.isNotEmpty() }?.let { Fact("Graphics", it) },
            Fact("This device", word) {
                val fits = fit.fit == Fit.TESTED || fit.fit == Fit.MEETS
                Icon(if (fits) Icons.Filled.CheckCircle else Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = color)
            },
        ))
        // Why it can't run stays in view; tips open on a press.
        if (fit.blocks.isNotEmpty()) FitText(fit.blocks.joinToString(" "), style = MaterialTheme.typography.bodyMedium, color = color)
        if (fit.advice.isNotEmpty()) FoldedText(fit.advice.joinToString(" "))
    }
}

/** Android's version for an SDK level, from 5 on: older ones can't run PortHub's ports anyway, so they say nothing. */
private fun androidVersion(sdk: Int): String? = when (sdk) {
    in 26..Int.MAX_VALUE -> CompatibilityResolver.androidName(sdk)
    25 -> "7.1"; 24 -> "7"; 23 -> "6"; 22 -> "5.1"; 21 -> "5"
    else -> null
}

/** The port's GitHub page, as "owner/name". */
internal fun repoOf(recipe: Recipe): String? =
    recipe.apk.repo ?: recipe.catalogId?.let { id -> PortHubApp.services.catalog.ports.value.firstOrNull { it.id == id }?.githubRepo }

/** The catalog's entry for [recipe]'s port, by its id or its repository. */
internal fun catalogOf(recipe: Recipe, ports: List<CatalogPort>): CatalogPort? {
    recipe.catalogId?.let { id -> ports.firstOrNull { it.id == id }?.let { return it } }
    val repo = recipe.apk.repo ?: return null
    val original = PortHubApp.services.credits.forRepo(repo).sourceUrl.removePrefix("https://github.com/")
    return ports.firstOrNull { it.githubRepo.equals(original, ignoreCase = true) }
}

/** Runs on one of PortHub's own runners, so PortHub made the port. */
private fun ownPort(recipe: Recipe) = recipe.ownApp || recipe.hadesAudio != null || dev.porthub.providers.Providers.of(recipe).ownApp

/** Who made the port: the catalog's developers, else the owner of its repository. */
internal fun developerOf(recipe: Recipe, entry: CatalogPort?): String? = when {
    ownPort(recipe) -> "PortHub"
    else -> entry?.developer ?: repoOf(recipe)?.let { PortHubApp.services.credits.forRepo(it).author }
}

private fun packageOf(recipe: Recipe) = PortHubApp.services.installer.knownPackage(recipe)
    ?.let { runCatching { PortHubApp.instance.packageManager.getPackageInfo(it, 0) }.getOrNull() }

/** Who made the port, its version and licence, the code and how to support them. Always in view. */
@Composable
internal fun AboutPort(game: LibraryGame, recipe: Recipe, entry: CatalogPort?, installed: Boolean, footer: Boolean) {
    val ctx = LocalContext.current
    val s = PortHubApp.services
    val credit = repoOf(recipe)?.takeIf { !ownPort(recipe) }?.let { s.credits.forRepo(it) }
    val info = remember(recipe, installed) { if (installed) packageOf(recipe) else null }
    val version = info?.versionName?.let { "$it, installed" }
        ?: entry?.release?.version?.takeIf { credit?.porthubBuild != true }
        ?: s.device.rules.ports[recipe.id]?.release
    SectionCard("Port and credits", Icons.Outlined.Info) {
        Facts(listOfNotNull(
            // The people who made the game and those who made its port are rarely the same.
            developerOf(recipe, entry)?.let { Fact("Port by", it) },
            entry?.publisher?.takeIf { it.isNotBlank() }?.let { Fact("Game from", it) },
            if (credit?.porthubBuild == true) Fact("Build", "PortHub's own, from their code") else null,
            version?.let { Fact("Version", it) },
            entry?.state?.let { Fact("Status", it) },
            PortNames.licence(entry?.license)?.let { Fact("Licence", it) },
            if (recipe.verified) Fact("Tested", "Not with your version of the game").takeIf { s.files.tested(game, recipe.id) == false } else Fact("Tested", if (game.store == Store.BACKUP) "Not yet" else "Not with the ${game.store.label} version"),
            info?.let { Fact("App", it.packageName) },
        ))
        if (recipe.noSource) FitText(
            "This port's code isn't public, so PortHub can't check what's in the app.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary,
        )
        recipe.androidApp?.let { id ->
            PageLink(Icons.Outlined.Shop, "Official Android version", "On Google Play") { ctx.openPage("https://play.google.com/store/apps/details?id=$id") }
        }
        if (credit != null) Column {
            PageLink(Icons.Outlined.Code, if (recipe.noSource) "Port's page on GitHub" else "Source code on GitHub") { ctx.openPage(credit.sourceUrl) }
            // Patreon has two addresses for one page: /name and /c/name.
            credit.donate.distinctBy { it.url.lowercase().trimEnd('/').replace("patreon.com/c/", "patreon.com/") }.forEach { link ->
                PageLink(Icons.Outlined.FavoriteBorder, "Support the developer", link.label) { ctx.openPage(link.url) }
            }
        }
        if (footer && entry?.listed == true) CatalogFooter()
    }
}

/** A row that opens a web page. */
@Composable
private fun PageLink(icon: ImageVector, label: String, under: String? = null, onClick: () -> Unit) {
    HorizontalDivider(color = PanelColors.line)
    Row(
        Modifier.bleed().focusRing(Corner).clip(Corner).clickable(role = Role.Button, onClick = onClick).heightIn(min = Dim.touch).padding(horizontal = 8.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        val ink = MaterialTheme.colorScheme.primary
        Icon(icon, null, Modifier.size(20.dp), tint = ink)
        Column(Modifier.weight(1f)) {
            FitText(label, style = MaterialTheme.typography.bodyMedium, color = ink, fontWeight = FontWeight.SemiBold)
            under?.let { FitText(it, style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle) }
        }
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Opens a web page", Modifier.size(18.dp), tint = ink)
    }
}

/** The catalog's data is CC BY 4.0: its credit goes right under what came from it. */
@Composable
private fun CatalogFooter() {
    val ctx = LocalContext.current
    HorizontalDivider(color = PanelColors.line)
    Row(
        Modifier.bleed().focusRing(Corner).clip(Corner).clickable(role = Role.Button) { ctx.openPage(CATALOG) }.heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        FitText("Catalogue data by OpenPortsGames · CC BY 4.0", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Opens a web page", Modifier.size(16.dp), tint = PanelColors.subtle)
    }
}

/** How many ports are listed before the rest fold away. */
private const val FEW = 4

/** Ports PortHub can't set up here, each opening its page. Those from OpenPortsGames come last, with its credit right below. */
@Composable
internal fun CommunityPorts(game: LibraryGame, ports: List<CatalogPort>) {
    if (ports.isEmpty()) return
    val ctx = LocalContext.current
    var all by rememberSaveable(game.key) { mutableStateOf(false) }
    val sorted = ports.sortedBy { it.listed }
    SectionCard("Community ports", Icons.Outlined.Groups) {
        Column {
            (if (all || ports.size <= FEW + 1) sorted else sorted.takeLast(FEW)).forEach { p ->
                HorizontalDivider(color = PanelColors.line)
                val page = if (p.listed) "${CATALOG}en/ports/${p.id}/" else p.sources.firstOrNull()
                Row(
                    Modifier.bleed().focusRing(Corner).clip(Corner)
                        .clickable(enabled = page != null, role = Role.Button) { page?.let { ctx.openPage(it) } }
                        .heightIn(min = Dim.row).padding(8.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        FitText(PortNames.short(p.title, p.game, p.githubRepo), fontWeight = FontWeight.SemiBold)
                        val facts = listOfNotNull(p.developer, p.state)
                        if (facts.isNotEmpty()) FitText(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    }
                    p.originalSystems.mapNotNull { Systems.forCatalog(it)?.code }.distinct().take(2).forEach { ConsoleMark(it, PanelColors.subtle) }
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Opens a web page", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (!all && ports.size > FEW + 1) LinkText("Show all ${ports.size}", arrow = false) { all = true }
            if (sorted.any { it.listed }) CatalogFooter()
        }
    }
}

/** The game's console release has ports too, on a page of their own. */
@Composable
internal fun ConsoleVersion(ports: List<CatalogPort>, onView: (() -> Unit)?) {
    val systems = ports.flatMap { it.originalSystems }.mapNotNull { Systems.forCatalog(it) }.distinct()
    if (systems.isEmpty()) return
    SectionCard("Console version", Icons.Outlined.SportsEsports, trailing = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { systems.take(3).forEach { ConsoleMark(it.code) } }
    }) {
        FitText(
            "Can be played from your own ${systems.joinToString(" or ") { it.label }} copy instead.",
            style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
        )
        if (onView != null) LinkText(if (ports.size > 1) "View console ports" else "View console port", Modifier.offset(x = (-8).dp), onClick = onView)
    }
}
