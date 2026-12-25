package dev.porthub.ui

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.Actions
import dev.porthub.JobState
import dev.porthub.PortHubApp
import dev.porthub.ports.Recipe
import dev.porthub.setup.Readiness
import dev.porthub.setup.SetupRecord
import dev.porthub.setup.SetupStages
import dev.porthub.setup.StageState
import dev.porthub.work.Hold
import dev.porthub.setup.SetupStatus
import dev.porthub.setup.SetupStep
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store

/**
 * A card in Activity. [line]: what it's doing. [count]: "Step 3 of 5". [progress]: measured, or counted in steps; null when
 * there's neither. [detail]: the job's own words. [game]: whose page it opens.
 */
internal class Task(
    val title: String, val line: String, val game: LibraryGame? = null, val count: String? = null, val progress: Float? = null, val percent: Boolean = false,
    val detail: String? = null, val running: Boolean = false, val cancel: (() -> Unit)? = null, val play: (() -> Unit)? = null,
    val pause: (() -> Unit)? = null, val resume: (() -> Unit)? = null,
    /** Waits for Wi-Fi: goes on over mobile data. */
    val mobile: (() -> Unit)? = null,
)

internal class Tasks(val active: List<Task>, val attention: List<Task>, val recent: List<Task>, val queued: List<Task> = emptyList(), val paused: List<Task> = emptyList()) {
    val count get() = active.size + queued.size + attention.size
    val summary get() = listOfNotNull(
        "${active.size} active".takeIf { active.isNotEmpty() || attention.size + queued.size + paused.size == 0 },
        "${queued.size} up next".takeIf { queued.isNotEmpty() },
        "${paused.size} paused".takeIf { paused.isNotEmpty() },
        (if (attention.size == 1) "1 needs attention" else "${attention.size} need attention").takeIf { attention.isNotEmpty() },
    ).joinToString(" / ")
}

/** What PortHub is doing, what waits for the player and what finished, from the same jobs and journal the game pages read. */
internal fun tasks(
    jobs: Map<String, JobState>, records: Map<String, SetupRecord>, hold: Hold?, games: List<Pair<LibraryGame, List<Recipe>>>, actions: Actions, ready: (LibraryGame, Recipe) -> Readiness,
): Tasks {
    val byKey = games.associateBy { it.first.key }
    val byRecipe = games.flatMap { (g, rs) -> rs.map { it.id to (g to it) } }.toMap()
    /** The copy a setup was for: the same recipe can serve a Steam and a GOG copy. */
    fun of(id: String): Pair<LibraryGame, Recipe>? = records[id]?.let { byKey[it.game] }?.let { (g, rs) -> rs.firstOrNull { it.id == id }?.let { g to it } } ?: byRecipe[id]
    val active = mutableListOf<Task>()
    val attention = mutableListOf<Task>()
    val queued = mutableListOf<Pair<Long, Task>>()
    val paused = mutableListOf<Task>()
    val shown = mutableSetOf<String>()
    for ((key, job) in jobs) if (job.running && key.startsWith("setup:")) {
        shown += key
        val (game, recipe) = of(key.removePrefix("setup:")) ?: continue
        shown += listOf(actions.downloadKey(game), actions.apkKey(recipe), actions.dataKey(recipe), actions.homeKey(recipe))
        recipe.companions.forEach { shown += "apk:$it" }
        val view = SetupStages.view(recipe, records[recipe.id], job, actions.setupPart(game, recipe, jobs), game.store == Store.BACKUP, actions.ownFolder(recipe, game) != null) ?: continue
        val stop = if (view.cancellable) ({ actions.cancel(game, recipe) }) else null
        val pause = if (view.pausable) ({ actions.pause(recipe) }) else null
        if (view.now.state == StageState.QUEUED) queued += (records[recipe.id]?.askedAt ?: 0L) to Task(game.name, view.message, game, cancel = stop, pause = pause)
        else if (view.waiting) attention += Task(game.name, view.message, game, cancel = stop)
        else active += Task(
            game.name, view.now.label, game, view.count, view.part ?: view.progress, percent = view.part != null,
            detail = view.message.ifBlank { view.now.about }, running = true, cancel = stop, pause = pause,
            mobile = if (hold == Hold.MOBILE && view.message == Hold.MOBILE.message) ({ PortHubApp.services.work.mobileThisTime() }) else null,
        )
    }
    for ((key, job) in jobs) if (job.running && key !in shown) {
        val rest = key.substringAfter(':')
        val game = byKey[rest]?.first ?: of(rest)?.first
        val title = game?.name ?: job.label
        if (SetupStages.waits(job.message)) attention += Task(title, job.message, game)
        else active += Task(title, job.label, game, progress = job.progress, percent = job.progress != null, detail = job.message.ifBlank { null }, running = true)
    }
    for (r in records.values.sortedByDescending { it.updatedAt }) {
        if (jobs["setup:${r.recipe}"]?.running == true || r.game !in byKey) continue
        if (r.status == SetupStatus.PAUSED) {
            val (game, recipe) = of(r.recipe) ?: continue
            paused += Task(r.name, if (r.step == SetupStep.PREFLIGHT) "Paused before its download" else "Paused while ${r.step.doing}", game, resume = { actions.resume(game, recipe) }, cancel = { actions.drop(recipe) })
        }
        if (r.step == SetupStep.PREFLIGHT && r.status != SetupStatus.INTERRUPTED) continue
        if (r.overtakenBy(records.values) { jobs["setup:$it"]?.running == true }) continue
        // One the player cancelled isn't brought up again.
        if (r.status == SetupStatus.INTERRUPTED) attention += Task(r.name, "PortHub closed while ${r.step.doing}. It can carry on from there.", byKey[r.game]?.first)
        else if (r.status == SetupStatus.STOPPED && r.error != null) attention += Task(r.name, "Setup stopped: ${r.error}", byKey[r.game]?.first)
    }
    val recent = records.values.filter { it.status == SetupStatus.DONE && jobs["setup:${it.recipe}"]?.running != true }.sortedByDescending { it.updatedAt }.mapNotNull { r ->
        val (game, recipe) = of(r.recipe) ?: return@mapNotNull null
        when (ready(game, recipe)) {
            Readiness.READY -> Task(game.name, "Installation complete", game, play = { actions.launchPort(recipe, game) })
            Readiness.STEPS_LEFT -> Task(game.name, "Installed. The port may ask for a step or two", game)
            else -> null
        }
    }.take(8)
    return Tasks(active, attention, recent, queued.sortedBy { it.first }.map { it.second }, paused)
}

@Composable
internal fun rememberTasks(games: List<Shown>): Tasks {
    val s = PortHubApp.services
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    val records by s.journal.records.collectAsStateWithLifecycle()
    val hold by s.work.hold.collectAsStateWithLifecycle()
    val own = remember(games) { games.filter { it.game.isMine }.map { it.game to (it.row.installable + it.row.selfBuilt) } }
    return remember(jobs, records, hold, own) { tasks(jobs, records, hold, own, s.actions, s.actions::readiness) }
}

@Composable
internal fun ActivityScreen(tasks: Tasks, rail: Boolean, menu: () -> Unit, back: () -> Unit, open: (String) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).padding(horizontal = if (rail) Dim.gutter else 16.dp)) {
            PageTitle("Activity", rail, menu, back) { Text(tasks.summary, color = PanelColors.subtle, style = MaterialTheme.typography.bodyMedium) }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(Dim.gap)) {
                val lead = with(tasks) { active + queued + paused + attention + recent }.firstOrNull()
                fun focus(t: Task) = if (t === lead) Modifier.focusRequester(first) else Modifier
                if (tasks.active.isNotEmpty()) GroupLabel("Active tasks")
                tasks.active.forEach { ActiveCard(it, focus(it), open) }
                if (tasks.queued.isNotEmpty()) GroupLabel("Up next", Modifier.padding(top = 4.dp))
                tasks.queued.forEach { NoteCard(it, Icons.Outlined.Schedule, PanelColors.subtle, focus(it), open) }
                if (tasks.paused.isNotEmpty()) GroupLabel("Paused", Modifier.padding(top = 4.dp))
                tasks.paused.forEach { NoteCard(it, Icons.Outlined.PauseCircle, PanelColors.subtle, focus(it), open) }
                if (tasks.attention.isNotEmpty()) GroupLabel("Needs attention", Modifier.padding(top = 4.dp))
                tasks.attention.forEach { NoteCard(it, Icons.Outlined.WarningAmber, MaterialTheme.colorScheme.tertiary, focus(it), open) }
                if (tasks.recent.isNotEmpty()) GroupLabel("Completed", Modifier.padding(top = 4.dp))
                tasks.recent.forEach { NoteCard(it, Icons.Outlined.CheckCircle, PanelColors.good, focus(it), open) }
                if (lead == null) Text("Nothing is being set up. Setups and downloads show here while they run.")
                if (tasks.active.isNotEmpty()) Text(
                    "Downloads carry on by themselves if Android closes PortHub or the connection drops.",
                    style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
                )
            }
        }
        HintBar(listOf("A" to "Open", "B" to "Back", "Start" to "Menu"))
    }
}

/** The part of a card that opens its game. What else the card offers sits beside it, where the D-pad can reach it. */
private fun Modifier.opens(t: Task, open: (String) -> Unit) = focusRing(Corner).clip(Corner).clickable(enabled = t.game != null, role = Role.Button) { t.game?.let { open(it.key) } }

@Composable
private fun ActiveCard(t: Task, modifier: Modifier, open: (String) -> Unit) = Column(
    Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(8.dp), Arrangement.spacedBy(6.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(modifier.weight(1f).opens(t, open).padding(4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            t.game?.let { StoreArt(it, Modifier.width(84.dp).aspectRatio(4f / 3f).clip(Corner)) }
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(t.title, fontWeight = FontWeight.Bold)
                Text(t.line, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            }
        }
        var menu by remember { mutableStateOf(false) }
        Box {
            IconButton({ menu = true }, Modifier.focusRing(CircleShape)) { Icon(Icons.Outlined.MoreHoriz, "More for ${t.title}") }
            DropdownMenu(menu, { menu = false }) {
                t.mobile?.let { DropdownMenuItem({ Text("Use mobile data this time") }, { menu = false; it() }, Modifier.focusTint()) }
                DropdownMenuItem({ Text("Pause") }, { menu = false; t.pause?.invoke() }, Modifier.focusTint(), enabled = t.pause != null)
                DropdownMenuItem({ Text("Cancel") }, { menu = false; t.cancel?.invoke() }, Modifier.focusTint(), enabled = t.cancel != null)
            }
        }
    }
    Column(Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp), Arrangement.spacedBy(6.dp)) {
        if (t.count != null || t.percent) Row {
            Text(t.count.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            if (t.percent) Text("${((t.progress ?: 0f) * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        if (t.progress != null) ThinBar(t.progress) else LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), trackColor = PanelColors.item)
        t.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle) }
    }
}

@Composable
private fun NoteCard(t: Task, icon: ImageVector, tint: Color, modifier: Modifier, open: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Row(modifier.weight(1f).opens(t, open).heightIn(min = 54.dp).padding(horizontal = 10.dp, vertical = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(t.title, fontWeight = FontWeight.Bold)
            Text(t.line, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        }
        if (t.play == null && t.cancel == null && t.game != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
    t.play?.let { IconButton(it, Modifier.focusRing(CircleShape)) { Icon(Icons.Outlined.PlayCircle, "Play ${t.title}") } }
    t.pause?.let { LinkText("Pause", arrow = false, onClick = it) }
    t.resume?.let { LinkText("Resume", arrow = false, onClick = it) }
    t.cancel?.let { LinkText("Cancel", arrow = false, color = Color.White, onClick = it) }
}
