package dev.porthub.ui

import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.PlayCircle
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.MoreVert
import dev.porthub.setup.Readiness
import dev.porthub.setup.SetupStages
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import android.widget.Toast
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.porthub.setup.SetupStatus
import dev.porthub.setup.SetupStep
import dev.porthub.Actions
import dev.porthub.JobState
import dev.porthub.PortHubApp
import dev.porthub.ports.DataSpec
import dev.porthub.ports.Offers
import dev.porthub.ports.PortCredit
import dev.porthub.ports.Recipe
import dev.porthub.ports.SetupLevel
import dev.porthub.vault.LocalCheck
import dev.porthub.store.LibraryGame

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameScreen(gameKey: String, actions: Actions, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val s = PortHubApp.services
    val library by s.library.collectAsStateWithLifecycle()
    val ownedGame = library.firstOrNull { it.key == gameKey }
    val unowned = if (ownedGame == null) s.discover.collectAsStateWithLifecycle().value else emptyList()
    val catalogPorts by s.catalog.ports.collectAsStateWithLifecycle()
    val game = ownedGame ?: unowned.firstOrNull { it.key == gameKey }
        ?: run { Text("Game not found in your library."); return }

    val runtimeChanges by s.gameSettings.runtimeChanges.collectAsStateWithLifecycle()
    val offers = remember(game, catalogPorts, runtimeChanges) { Offers.forGame(game, s.recipes, s.catalog.matchesFor(game.name)) }
    val recipes = remember(offers) { offers.recipes + offers.generic.mapNotNull { Actions.genericRecipe(it, game) } }
    // Fully automatic installers lead; the others fold away as alternatives.
    val (primaryRecipes, alternativeRecipes) = remember(recipes) { Offers.primaryAndAlternatives(recipes) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    // Ports of a console release that share this store game's name: they need your console copy instead.
    val consolePorts = offers.consolePorts
    val listed = remember(game, catalogPorts) { s.catalog.matchesFor(game.name) }

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // One-tap setup waiting on a Settings screen: "<recipe id>|<settings action>".
    var pendingSetup by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRefresh by rememberSaveable { mutableStateOf(false) }
    // Converting an .nsp/.xci: asks whether to apply a title update too (answered by the dialog below).
    var updatePrompt by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    /** A conversion that's waiting for the player's Switch keys: its port, and whether the whole setup follows. */
    var needsKeys by remember { mutableStateOf<Pair<Recipe, Boolean>?>(null) }
    /**
     * Step 1 for a console port with no backup yet: pick the file, check it's this game, then open the
     * backup's own page and import it (or run the whole setup when [setUp] is set).
     */
    fun pickBackup(r: Recipe, setUp: Boolean, folder: Boolean = false, fromIso: Boolean = false, convert: Boolean = false) {
        if (convert && !s.switchConvert.hasKeys()) { needsKeys = r to setUp; return }
        scope.launch {
            if ((folder || fromIso || convert) && !s.placer.hasAllFilesAccess()) {
                Toast.makeText(ctx, "Turn on ${dev.porthub.ports.FileAccess.label}, then try again.", Toast.LENGTH_LONG).show()
                ctx.startActivity(dev.porthub.ports.FileAccess.settingsIntent(ctx))
                return@launch
            }
            fun localFile(uri: android.net.Uri) = dev.porthub.backup.Backups.documentToPath(uri)?.let { java.io.File(it) }?.takeIf { it.isFile }
            val path = if (convert) {
                // Switch ports that want exefs/romfs folders: convert the user's .nsp/.xci with their own keys.
                val base = s.actions.pickFile()?.let { localFile(it) ?: run {
                    Toast.makeText(ctx, "Pick a file on internal storage or an SD card.", Toast.LENGTH_LONG).show(); null
                } } ?: return@launch
                val wantUpdate = CompletableDeferred<Boolean>().also { updatePrompt = it }.await()
                val update = if (wantUpdate) s.actions.pickFile()?.let { localFile(it) } else null
                val dest = java.io.File(base.parentFile, base.nameWithoutExtension + " (extracted)")
                actions.convertSwitch(r, game, base, update, dest).await() ?: return@launch
            } else if (fromIso) {
                // Xbox / Xbox 360 ports that want the disc as a folder: extract the ISO next to it (or where the port reads).
                val uri = s.actions.pickFile() ?: return@launch
                val iso = dev.porthub.backup.Backups.documentToPath(uri)?.let { java.io.File(it) }?.takeIf { it.isFile } ?: run {
                    Toast.makeText(ctx, "Pick an ISO on internal storage or an SD card.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (!dev.porthub.backup.Xiso.isXiso(iso)) {
                    Toast.makeText(ctx, "${iso.name} isn't an Xbox or Xbox 360 disc image.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val dest = s.backups.inputFor(r)?.extractTo
                    ?.let { java.io.File(android.os.Environment.getExternalStorageDirectory(), it) }
                    ?: java.io.File(iso.parentFile, iso.nameWithoutExtension)
                actions.extractIso(r, game, iso, dest).await() ?: return@launch
            } else if (folder) {
                val tree = s.actions.pickFolder("Your ${game.name} folder") ?: return@launch
                s.backups.addGameFolder(tree) ?: run {
                    Toast.makeText(ctx, "Pick a folder on internal storage or an SD card.", Toast.LENGTH_LONG).show()
                    return@launch
                }
            } else {
                val uri = s.actions.pickFile() ?: return@launch
                runCatching { s.backups.addFile(uri) }.getOrElse {
                    Toast.makeText(ctx, "Couldn't read that file: ${it.message}", Toast.LENGTH_LONG).show()
                    return@launch
                }
            }
            // Ports that read a fixed folder (the disc was just extracted there): nothing to copy, only install and open.
            if (fromIso && s.backups.inputFor(r)?.extractTo != null) {
                if (setUp) actions.setUp(s.backups.gameForPath(path) ?: game, r.copy(data = DataSpec(mode = "none")))
                return@launch
            }
            var real = s.backups.gameForPath(path)
            // Catalog ports have no hashes to check against: the page the file was picked on decides the game.
            val generic = r.catalogId != null && r.backup == null
            if (generic && real != null && real.meta["recipes"].isNullOrEmpty()) {
                s.backups.assign(path, game.name, game.meta["system"].orEmpty())
                real = s.backups.gameForPath(path)
            }
            val port = if (generic) s.catalog.ports.value.firstOrNull { it.id == r.catalogId } else null
            val target = real?.let { g -> port?.let { Actions.genericRecipe(it, g) } ?: r }
            when {
                real == null -> {
                    s.backups.removeFile(path)
                    Toast.makeText(ctx, "That ${if (folder || fromIso) "folder" else "file"} isn't a backup PortHub knows.", Toast.LENGTH_LONG).show()
                }
                !generic && r.id !in real.meta["recipes"].orEmpty().split(',') -> Toast.makeText(
                    ctx, "That's ${real.name}, not ${game.name}. Added it to your library.", Toast.LENGTH_LONG,
                ).show()
                else -> {
                    onOpen(real.key)
                    val t = target ?: r
                    if (setUp && missingPermissionIntent(ctx, t) == null) actions.setUp(real, t)
                    else actions.downloadGame(real, t)
                }
            }
        }
    }

    fun startSetup(r: Recipe, refresh: Boolean = false) {
        val missing = missingPermissionIntent(ctx, r)
        if (missing != null) {
            pendingSetup = "${r.id}|${missing.action}"
            pendingRefresh = refresh
            ctx.startActivity(missing)
        } else if (game.isPlaceholder) {
            pendingSetup = null
            val input = s.backups.inputFor(r)
            val extracted = input?.extractTo?.let { extractedDisc(it) } == true
            // Ports that read a fixed folder: extract the user's ISO there, then install and open the port.
            if (input?.iso == true && input.extractTo != null && !extracted) pickBackup(r, setUp = true, fromIso = true)
            // Ports that read their files themselves (or need a computer first): setup just installs the port.
            else if (input?.noPick == true) actions.setUp(game, r.copy(data = DataSpec(mode = "none")))
            else pickBackup(r, setUp = true, folder = input?.pick == "folder")
        } else {
            pendingSetup = null
            actions.setUp(game, r, refresh)
        }
    }

    val ownFolders by s.vault.sources.collectAsStateWithLifecycle()
    /** Whether [r] can be set up from the player's own copy of the game, bought anywhere. */
    fun takesFolder(r: Recipe) = game.store != dev.porthub.store.Store.BACKUP && LocalCheck.supports(r)
    /** The recipe the player is choosing their own files for, by its id: it outlives a turn of the device. */
    var ownFilesId by rememberSaveable { mutableStateOf<String?>(null) }
    val ownFilesFor = recipes.firstOrNull { it.id == ownFilesId }
    var guide by rememberSaveable { mutableStateOf(false) }
    // The files were checked on their own page, which sent the player here to go on.
    LaunchedEffect(Unit) {
        val id = s.imports.setUp.value ?: return@LaunchedEffect
        s.imports.setUp.value = null
        recipes.firstOrNull { it.id == id }?.let { startSetup(it) }
    }
    needsKeys?.let { (r, setUp) ->
        AlertDialog(
            onDismissRequest = { needsKeys = null },
            title = { Text("Add your Switch's keys") },
            text = { Text("Converting this game needs prod.keys from your own Switch. They stay on this device. You can also manage them in Settings, System files and keys.") },
            confirmButton = {
                TextButton(modifier = Modifier.buttonRing(), onClick = {
                    scope.launch {
                        val uri = actions.pickFile() ?: return@launch
                        runCatching { s.switchConvert.importKeys(uri) }
                            .onSuccess { needsKeys = null; pickBackup(r, setUp, convert = true) }
                            .onFailure { Toast.makeText(ctx, it.message ?: "PortHub couldn't read that file.", Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Choose prod.keys") }
            },
            dismissButton = { TextButton({ needsKeys = null }, Modifier.buttonRing()) { Text("Cancel") } },
        )
    }
    val browse by s.imports.browse.collectAsStateWithLifecycle()
    if (browse == null) ownFilesFor?.let { r ->
        ChooseFilesSheet(dev.porthub.vault.Wanted(game, r), { zip, keys -> s.imports.pick(zip, keys, dev.porthub.vault.Wanted(game, r), emptyList()) }, { ownFilesId = null; guide = true }) { ownFilesId = null }
    }
    if (guide) TransferSheet(null) { guide = false }

    // Bumped on resume so permission and "installed" checks refresh after visiting Settings or the installer.
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        pendingSetup?.let { pending ->
            val (id, action) = pending.split('|', limit = 2)
            val r = recipes.firstOrNull { it.id == id }
            val stillMissing = r?.let { missingPermissionIntent(ctx, it) }
            when {
                r == null -> pendingSetup = null
                stillMissing?.action == action -> pendingSetup = null // not granted; don't nag
                else -> startSetup(r, pendingRefresh)
            }
        }
        onPauseOrDispose {}
    }

    updatePrompt?.let { prompt ->
        val answer = { yes: Boolean -> prompt.complete(yes); updatePrompt = null }
        AlertDialog(
            onDismissRequest = { answer(false) },
            title = { Text("Apply an update?") },
            text = {
                Text(
                    "Only if the port needs a certain game version (step 1 says). Pick that update's .nsp next."
                )
            },
            confirmButton = { TextButton(modifier = Modifier.buttonRing(), onClick = { answer(true) }) { Text("Pick update") } },
            dismissButton = { TextButton(modifier = Modifier.buttonRing(), onClick = { answer(false) }) { Text("No update") } },
        )
    }
    // Ports installed for this game, for the Play buttons up top (re-checked on resume via tick). A port PortHub can't
    // install ("unavailable": the player builds the APK themselves) counts once its app is there.
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    val hades = recipes.singleOrNull()?.takeIf { it.hadesAudio != null && it.unavailable == null && !game.isUnowned }
    val setup = hades?.let { jobs[actions.setupKey(it)] }
    val journal by s.journal.records.collectAsStateWithLifecycle()
    val working = setup?.running == true
    val saving = hades != null && jobs[actions.cloudKey(game)]?.running == true
    val installedRecipes = remember(recipes, tick, working) {
        recipes.filter(s::isInstalled)
            .distinctBy { s.installer.knownPackage(it) }
    }
    val newRunner by androidx.compose.runtime.produceState(false, hades?.id, tick, working) {
        value = hades != null && !working && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { actions.canUpdateHadesRunner() }
    }
    val bestRecipe = primaryRecipes.firstOrNull { it.unavailable == null } ?: recipes.firstOrNull { it.unavailable == null }
    val firstAction = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    var manage by remember { mutableStateOf(false) }
    var page by rememberSaveable(gameKey) { mutableStateOf(GamePage.LAUNCH) }
    val pageEntry = remember { FocusRequester() }
    // Changing tabs leaves the D-pad where it is.
    LaunchedEffect(gameKey, if (page in GamePage.tabs) GamePage.LAUNCH else page) {
        // Land the D-pad on Play (or Set up), so A starts the game straight away. Opened by touch, the page holds
        // focus instead and hands it to Play at the first press (see dpadEntry).
        if (page == GamePage.SETTINGS) return@LaunchedEffect
        runCatching { rootFocus.requestFocus() }
        delay(80)
        runCatching { (if (page in GamePage.tabs) firstAction else pageEntry).requestFocus() }
    }
    val settingsTab = remember { FocusRequester() }
    val tabSteps = remember { kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 4) }
    // The installed ports have settings of their own; before that, the one Set up would install.
    val withSettings = installedRecipes.ifEmpty { listOfNotNull(bestRecipe) }
    val inSettings = page == GamePage.SETTINGS && withSettings.isNotEmpty()
    // The same game in the player's other stores. This copy's own choices come first.
    val allCopies by s.copies.collectAsStateWithLifecycle()
    val copies = listOf(gameKey) + allCopies[gameKey].orEmpty().filter { it != gameKey }
    // Play starts one port: the one chosen under Installers, or the first that's installed.
    var chosen by rememberSaveable(gameKey) { mutableStateOf(copies.firstNotNullOfOrNull(s.shelf::port)) }
    LaunchedEffect(working) { if (!working) s.shelf.port(gameKey)?.let { chosen = it } }
    val selected = installedRecipes.firstOrNull { it.id == chosen } ?: installedRecipes.firstOrNull()
    val port = selected ?: recipes.firstOrNull { it.id == chosen && it.unavailable == null } ?: bestRecipe ?: recipes.firstOrNull()
    // The installer the Installers tab is about: the one Play or Set up uses, until another is marked there.
    var marked by rememberSaveable(gameKey) { mutableStateOf<String?>(null) }
    val viewed = recipes.firstOrNull { it.id == marked } ?: port
    val mark = { r: Recipe ->
        marked = r.id
        // Play starts the installed one marked last; before any is installed, Set up game follows the mark.
        if (r in installedRecipes) s.shelf.setPort(gameKey, r.id)
        if (r in installedRecipes || installedRecipes.isEmpty()) chosen = r.id
    }
    val settingUp = recipes.firstOrNull { jobs[actions.setupKey(it)]?.running == true }
    val play = { r: Recipe -> if (!saving && jobs[actions.setupKey(r)]?.running != true) actions.launchPort(r, game); Unit }
    /** The setup of [r] as the checklist shows it: running, or where the last one stopped. */
    fun setupOf(r: Recipe) = SetupStages.view(
        r, journal[r.id], jobs[actions.setupKey(r)], actions.setupPart(game, r, jobs), backup = game.store == dev.porthub.store.Store.BACKUP,
        own = actions.ownFolder(r, game) != null,
    )
    val check = rememberPortCheck(game, port, selected != null, tick, port?.let { jobs[actions.setupKey(it)] })
    val canPlay = selected != null && settingUp != selected && !saving && !deleting

    val view = settingUp?.let(::setupOf)
    val hold by s.work.hold.collectAsStateWithLifecycle()
    val paused = port != null && journal[port.id]?.status == SetupStatus.PAUSED
    val played = copies.any { s.history.lastPlayed(it) > 0 }
    val whole = selected != null && view == null && !saving && check.problem == null
    val status: Pair<String, Color>? = when {
        !whole -> null
        check.status?.running == true -> "Open now" to PanelColors.good
        check.ready == Readiness.READY -> "Ready to play" to PanelColors.good
        check.ready == Readiness.UNFINISHED -> "Setup not finished" to MaterialTheme.colorScheme.tertiary
        else -> "Installed" to PanelColors.subtle
    }

    // The other tabs lay the top of the page out smaller, which would drop the focus from its button.
    var onAction by remember { mutableStateOf(false) }
    fun keepFocus() { scope.launch { delay(60); runCatching { firstAction.requestFocus() } } }
    val action: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        val first = Modifier.focusRequester(firstAction).onFocusChanged { onAction = it.hasFocus }
        val error = MaterialTheme.colorScheme.error
        val warn = MaterialTheme.colorScheme.tertiary
        val toDetails = { page = GamePage.DETAILS; keepFocus() }
        val saves = jobs[actions.cloudKey(game)]
        // How much setting up takes, until it's done.
        if (selected == null && view == null) port?.let { p ->
            Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                SetupLevel.of(p, if (game.store == dev.porthub.store.Store.BACKUP) s.backups.inputFor(p) else null)?.let { LevelPill(it) }
                if (!p.verified) UnverifiedPill()
                if (takesFolder(p)) FilesPill(p)
            }
            // Before the button, so nobody sets up something that can't run here.
            if (page == GamePage.LAUNCH) RowCard(listOf({ CompatibilityRow(p) }))
        }
        when {
            view != null -> SetupStageContent(view, first, onChecklist = { page = GamePage.PROGRESS }, onPause = { actions.pause(settingUp) },
                onMobile = if (hold == dev.porthub.work.Hold.MOBILE && view.message == dev.porthub.work.Hold.MOBILE.message) ({ s.work.mobileThisTime() }) else null) { actions.cancel(game, settingUp) }
            game.isUnowned && (port == null || !takesFolder(port) || selected == null && gameKey !in ownFolders) -> {
                val store = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://store.steampowered.com/app/${game.id}/"))) }
                val own = port?.takeIf { takesFolder(it) && s.device.check(it).blocks.isEmpty() }
                val blocked = port?.let { p -> p.unavailable ?: s.device.check(p).blocks.joinToString(" ").ifEmpty { null } }
                if (blocked != null) StatusLine(blocked, error)
                else StatusLine(if (own == null) "Connect the store you have it on, and you can set it up here." else "Use your existing PC copy to set up this port.")
                if (own == null) PrimaryButton("Get the game on Steam", first, onClick = store) else {
                    PrimaryButton("Choose game files", first) { ownFilesId = own.id }
                    LinkText("Get the game on Steam", onClick = store)
                }
            }
            port == null -> {
                StatusLine("No Android port for this game yet.")
                if (listed.isNotEmpty() || consolePorts.isNotEmpty()) LinkText("See what's listed", first, onClick = toDetails)
            }
            selected != null -> {
                when {
                    saving -> StatusLine(saves?.let { it.message.ifBlank { it.label } } ?: "Syncing saves", MaterialTheme.colorScheme.primary)
                    check.problem != null -> StatusLine(check.problem, warn)
                    check.ready == Readiness.STEPS_LEFT && !played -> StatusLine("The Installers tab lists what to do the first time you open it.")
                }
                if (check.ready == Readiness.UNFINISHED) {
                    PrimaryButton(if (paused) "Resume setup" else "Continue setup", first, enabled = !deleting && !saving) { startSetup(selected) }
                    if (actions.ownFolder(selected, game) != null) LinkText("Choose other files", arrow = false) { ownFilesId = selected.id }
                    LinkText("Play anyway", arrow = false) { if (canPlay) play(selected) }
                } else PrimaryButton("Play", first, enabled = canPlay, icon = Icons.Outlined.PlayCircle) { play(selected) }
                check.FailedStartCard(game, selected)
                if (installedRecipes.size > 1 && page != GamePage.DETAILS) LinkText("${dev.porthub.ports.PortNames.short(selected.name, game.name, repoOf(selected))} / ${installedRecipes.size} installed", onClick = toDetails)
            }
            else -> {
                val profile by s.device.profile.collectAsStateWithLifecycle()
                val fit = remember(port, profile) { s.device.check(port) }
                val blocked = port.unavailable ?: fit.blocks.joinToString(" ").takeIf { fit.blocks.isNotEmpty() }
                val stopped = journal[port.id]?.takeIf { paused || it.step != SetupStep.PREFLIGHT && it.status != SetupStatus.DONE }
                val failed = jobs[actions.setupKey(port)]?.error ?: stopped?.error
                val input = if (game.store == dev.porthub.store.Store.BACKUP) s.backups.inputFor(port) else null
                val gone = input?.pick == "gone"
                when {
                    blocked != null -> StatusLine(blocked, error)
                    gone -> StatusLine("This port was taken down and can't be installed.", error)
                    failed != null -> StatusLine("Setup stopped: $failed", error)
                    paused -> StatusLine(if (s.journal[port.id]?.step == SetupStep.PREFLIGHT) "Setup is paused before its download." else "Setup is paused. What's downloaded is kept.", warn)
                    stopped != null -> StatusLine("Setup stopped while ${stopped.step.doing}. Files that are right are kept.", warn)
                    game.isPlaceholder && input != null && input.needs.isNotBlank() -> StatusLine("Needs: ${input.needs}")
                    fit.advice.isNotEmpty() -> StatusLine(fit.advice.joinToString(" "), warn)
                    ownFolders[gameKey] != null && actions.ownFolder(port, game) != null -> StatusLine("From your own files in \"${ownFolders.getValue(gameKey).name}\".")
                    s.files.isDownloaded(game) -> StatusLine("The game files are already downloaded.")
                }
                if (port.noSource) StatusLine("The port's author hasn't shared its code.", warn)
                PrimaryButton(
                    if (paused) "Resume setup" else if (stopped != null) "Continue setup" else if (failed != null) "Try again" else "Set up game",
                    first, enabled = blocked == null && !gone && !deleting,
                ) { startSetup(port) }
                if (failed != null && blocked == null) LinkText("Report this problem", arrow = false) { actions.reviewReport(game, port) }
                if (blocked == null && ownFolders[gameKey] != null && actions.ownFolder(port, game) != null) LinkText("Choose other files", arrow = false) { ownFilesId = port.id }
                if (recipes.size > 1 && page != GamePage.DETAILS) LinkText("${recipes.size} installers available", onClick = toDetails)
            }
        }
        // What the last saves job did, or why it stopped.
        if (view == null && !saving) saves?.let { it.error ?: it.message }?.takeIf { it.isNotBlank() }?.let { StatusLine(it, if (saves.error == null) PanelColors.subtle else error) }
    }

    val saveStatus = if (game.isUnowned || port == null) null else rememberSaveStatus(game, recipes, cloud = selected != null, again = chosen to tick)
    var cloud by remember { mutableStateOf(false) }
    var telling by remember { mutableStateOf<Recipe?>(null) }
    telling?.let { r -> PlayReportDialog(game, r) { telling = null } }
    if (cloud) CloudSavesPanel(game, recipes) { cloud = false }
    val overview: @Composable () -> Unit = {
        RowCard(buildList<@Composable () -> Unit> {
            // Until it's set up, this is above the button.
            port?.takeIf { selected != null || view != null }?.let { p -> add { CompatibilityRow(p, if (p == selected) { { telling = p } } else null) } }
            if (saveStatus != null && game.store != dev.porthub.store.Store.BACKUP) add {
                val syncing = jobs[actions.cloudKey(game)]?.running == true
                IconRow(
                    saveStatus.icon, game.cloudName, if (syncing) "Syncing" else saveStatus.line(), tint = saveStatus.color(),
                    later = saveStatus.line().takeIf { saveStatus.kind == dev.porthub.saves.SaveStatus.Kind.UNSUPPORTED },
                ) { cloud = true }
            }
            port?.takeIf(::takesFolder)?.let { p -> add { FileRequirements(p) } }
            port?.let { p -> add {
                val by = developerOf(p, catalogOf(p, catalogPorts))
                IconRow(Icons.Outlined.Inventory2, "Port and credits", listOfNotNull(dev.porthub.ports.PortNames.short(p.name, game.name, repoOf(p)), by?.let { "by $it" }).joinToString(", ")) { page = GamePage.DETAILS }
            } }
            if (isEmpty()) add { Text("No Android port for this game yet.", Modifier.padding(12.dp)) }
        })
    }

    val storage: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            GameStorage(game, recipes, listOf(tick, deleting))
            // Ports built with the game inside their app: once the port has imported it, that copy can go.
            installedRecipes.filter { it.embed != null }.forEach { r ->
                val slim = jobs[actions.slimKey(r)]
                val bytes = remember(r.id, slim?.running, slim?.error) { actions.embeddedBytes(r) }
                if (slim?.running == true || bytes > 0) FlatRow(
                    "Free up ${formatSize(bytes)}",
                    slim?.let { it.error ?: it.message.ifBlank { null } } ?: "Removes the copy of the game inside ${r.name}, which has already imported it.",
                    enabled = slim?.running != true,
                ) { actions.removeEmbeddedCopy(r) }
            }

            // A Unity game's bundles, copied to shared storage by its build (hundreds of MB to gigabytes).
            val bundleDirs = if (recipes.any { it.unity != null }) s.unityBuilder.bundleDirs(actions.folderName(game)) else emptyList()
            val hasDownload = s.files.dir(game).exists()
            val hasBundles = bundleDirs.any { it.exists() }
            if ((hasDownload || hasBundles) && settingUp == null) {
                // A download or build still using the files: deleting under it would break both.
                val busy = jobs[actions.downloadKey(game)]?.running == true ||
                    recipes.any { r -> listOf(actions.setupKey(r), actions.apkKey(r)).any { jobs[it]?.running == true } }
                val isBackup = game.store == dev.porthub.store.Store.BACKUP
                var alsoBundles by remember { mutableStateOf(false) }
                // Cancelled, failed or out of space part-way: say what's taking the space and offer it back.
                if (hasDownload && !s.files.isDownloaded(game) && !busy && !deleting) {
                    val size by androidx.compose.runtime.produceState<Long?>(null, game.key, tick) {
                        value = withContext(Dispatchers.IO) { s.files.sizeBytes(game) }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (isBackup) "Unfinished import" else "Unfinished download", fontWeight = FontWeight.SemiBold)
                            Text(
                                (if (isBackup) "The import" else "The download") + " stopped before it finished" +
                                    (size?.let { " and takes ${formatSize(it)}" } ?: "") +
                                    ". Set up again to carry on from there, or delete it to free the space.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                // After setup the port has its own copy: offer to free the space PortHub's download takes.
                if (hasDownload && s.files.isPlaced(game) && !s.files.isKept(game) && !busy && !deleting) {
                    val size by androidx.compose.runtime.produceState<Long?>(null, game.key, tick) {
                        value = withContext(Dispatchers.IO) { s.files.sizeBytes(game) }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Free up space", fontWeight = FontWeight.SemiBold)
                            Text(
                                (if (isBackup) "PortHub's copy of this backup" else "The download") +
                                    (size?.let { " (${formatSize(it)})" } ?: "") +
                                    " isn't needed to play anymore. Setting up again would " +
                                    (if (isBackup) "re-import it." else "re-download it."),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { s.files.keep(game); tick++ }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) { Text("Keep it") }
                            }
                        }
                    }
                }
                HorizontalDivider()
                TextButton(enabled = !busy && !deleting, onClick = { confirmDelete = true }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp)),
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = if (hades != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                    )) {
                    Text(
                        when {
                            deleting -> "Deleting…"
                            !hasDownload -> "Delete the game's copied files"
                            isBackup -> "Delete PortHub's copy (keeps your original)"
                            else -> "Delete downloaded files"
                        }
                    )
                }
                if (confirmDelete) AlertDialog(
                    onDismissRequest = { confirmDelete = false },
                    title = {
                        Text(
                            when {
                                !hasDownload -> "Delete the game's copied files?"
                                isBackup -> "Delete PortHub's copy?"
                                else -> "Delete the downloaded files?"
                            }
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hasDownload) Text(
                                if (isBackup) "Your original backup and installed ports stay."
                                else "Installed ports and their game files stay. You can download again later."
                            )
                            if (hasBundles) {
                                val path = "Internal storage/PortHub/${actions.folderName(game)}/StreamingAssets"
                                if (hasDownload) Row(verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.Checkbox(checked = alsoBundles, onCheckedChange = { alsoBundles = it }, modifier = Modifier.buttonRing())
                                    Text("Also delete the files the game app reads, in $path", style = MaterialTheme.typography.bodySmall)
                                }
                                else Text("Deletes $path.", style = MaterialTheme.typography.bodySmall)
                                if (alsoBundles || !hasDownload) Text(
                                    "Saves stay. The game won't start until you set it up again.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(modifier = Modifier.buttonRing(), onClick = {
                            confirmDelete = false
                            deleting = true
                            val dropBundles = hasBundles && (alsoBundles || !hasDownload)
                            // Gigabytes of files: never on the main thread, which Android would kill as unresponsive.
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (hasDownload) s.files.delete(game)
                                    if (dropBundles) bundleDirs.forEach { it.deleteRecursively() }
                                }
                                deleting = false
                                alsoBundles = false
                                tick++
                            }
                        }) { Text("Delete") }
                    },
                    dismissButton = { TextButton(modifier = Modifier.buttonRing(), onClick = { confirmDelete = false }) { Text("Cancel") } },
                )
            }
            Text(
                "${android.text.format.Formatter.formatShortFileSize(ctx, ctx.filesDir.usableSpace)} free on this device. The build cache is under Game settings, Advanced.",
                Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
            )
        }
    }

    // The same game's console page, where its ports can be set up from the player's own copy.
    val consolePage = remember(library, consolePorts) {
        if (consolePorts.isEmpty()) null else library.firstOrNull { it.store == dev.porthub.store.Store.BACKUP && dev.porthub.ports.Catalog.sameGame(it.name, game.name) }
    }
    val toConsole = consolePage?.let { page -> { onOpen(page.key) } }
    // Ports with no installer above.
    val others = remember(listed, recipes) {
        val shown = recipes.mapNotNull { catalogOf(it, catalogPorts)?.id }.toSet()
        listed.filter { it.id !in shown }
    }
    val details: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
            viewed?.let { r ->
                val input = if (game.store == dev.porthub.store.Store.BACKUP) s.backups.inputFor(r) else null
                // The generic "pick it when the port asks" note doesn't fit ports that read files themselves.
                val misfit = r.catalogId != null && r.backup == null && input != null && (game.isPlaceholder || input.noPick)
                val notes = if (misfit) "" else r.notes
                InstallersLayout(
                    // Fully automatic ones lead.
                    choose = { ChooseInstaller(game, primaryRecipes + alternativeRecipes, r, bestRecipe, installedRecipes, notes, mark) },
                    compatibility = { CompatibilityCard(game, r) },
                    // A private import uses a temporary read grant, even on the first install.
                    permissions = { if ((!game.isUnowned || takesFolder(r)) && hades == null && r.unavailable == null) key(tick) { PermissionsCard(needsFileAccess = r.data.mode != "private") } },
                    steps = {
                        if (hades != null) HadesInstallation(
                            hades, setup,
                            installedRecipes.isNotEmpty(), s.files.isDownloaded(game), !saving && !deleting,
                            onReinstall = { startSetup(hades) }, onUpdate = { startSetup(hades, true) },
                            onRunner = { actions.updateHadesRunner(game, hades) }.takeIf { newRunner },
                        ) else if (!game.isUnowned || takesFolder(r)) key(r.id to tick) {
                            RecipeCard(
                                game, r, actions, onSetUp = { if (game.isUnowned && gameKey !in ownFolders) ownFilesId = r.id else startSetup(r) },
                                onOwnFiles = { ownFilesId = r.id }.takeIf { takesFolder(r) },
                                onPickBackup = { pickBackup(r, setUp = false) },
                                onPickFolder = { pickBackup(r, setUp = false, folder = true) },
                                onExtractIso = { pickBackup(r, setUp = false, fromIso = true) },
                                onConvert = { pickBackup(r, setUp = false, convert = true) },
                            )
                        }
                    },
                    about = { AboutPort(game, r, catalogOf(r, catalogPorts), r in installedRecipes, footer = others.none { it.listed }) },
                    others = { ConsoleVersion(consolePorts, toConsole); CommunityPorts(game, others) },
                )
            } ?: Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { ConsoleVersion(consolePorts, toConsole); CommunityPorts(game, others) }
            if (game.store == dev.porthub.store.Store.BACKUP && !game.isPlaceholder) BackupCard(game, hasRecipe = recipes.any { it.backup != null })
        }
    }

    if (manage) PanelDialog({ manage = false }) {
        val r = selected
        val home = r?.let { jobs[actions.homeKey(it)] }
        val favourites by s.shelf.favourites.collectAsStateWithLifecycle()
        ManageGame(
            favourite = copies.any { it in favourites },
            home = if (r?.launch != null && !actions.hasHomeApp(r) && home?.running != true) "Add to home screen" else null,
            uninstall = r?.takeIf { settingUp == null }?.let { uninstallWarning(it) },
            updates = if (r != null && game.store != dev.porthub.store.Store.BACKUP) "Not ready yet. Set up again, in Installers, gets the newest files." else null,
            report = port?.let { jobs[actions.reportKey(it)] },
            onFavourite = { s.shelf.setFavourite(gameKey, copies.none { it in favourites }, copies) },
            otherCopies = library.filter { it.key in copies && it.key != gameKey }.map { g -> g.store.label to { s.shelf.choose(g.key); onOpen(g.key) } },
            onHome = { r?.let { actions.addToHomeScreen(game, it) } },
            onReport = port?.let { p -> { manage = false; actions.reviewReport(game, p); Unit } },
            onTell = r?.let { { manage = false; telling = it } },
            onUninstall = { r?.let { scope.launch { s.installer.knownPackage(it)?.let { pkg -> if (s.installer.uninstall(pkg)) s.previousApps.delete(it.id) }; tick++ } } },
            onClose = { manage = false },
        )
    }

    // A Surface (not a bare Box) so text and icons get the theme's light content colour.
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize().dpadEntry(rootFocus) {
            runCatching { (when (page) { in GamePage.tabs -> firstAction; GamePage.SETTINGS -> settingsTab; else -> pageEntry }).requestFocus() }
        }.onPreviewKeyEvent { e ->
            when {
                inSettings && Gamepad.button(e) == Gamepad.Button.L1 -> tabSteps.tryEmit(-1)
                inSettings && Gamepad.button(e) == Gamepad.Button.R1 -> tabSteps.tryEmit(1)
                page in GamePage.tabs && Gamepad.button(e).let { it == Gamepad.Button.L1 || it == Gamepad.Button.R1 } -> {
                    GamePage.tabs.getOrNull(GamePage.tabs.indexOf(page) + if (Gamepad.button(e) == Gamepad.Button.L1) -1 else 1)?.let { val held = onAction; page = it; if (held) keepFocus() }
                    true
                }
                Gamepad.button(e) == Gamepad.Button.START && page in GamePage.tabs && canPlay -> { selected?.let(play); true }
                // Compose spends the first Back on dropping focus (a TV habit), which made B need two presses here.
                e.key == Key.Back || e.key == Key.ButtonB -> { if (e.type == KeyEventType.KeyUp) { if (page !in GamePage.tabs) page = GamePage.LAUNCH else onBack() }; true }
                else -> false
            }
        },
    ) { Box(Modifier.fillMaxSize()) {
        // The game's art, blurred and dimmed behind its pages. Android before 12 can't blur, and would show it sharp.
        val blurOn by LibraryFilters.blur
        if (page in GamePage.tabs && android.os.Build.VERSION.SDK_INT >= 31) {
            AsyncImage(
                model = artOf(game).header.firstOrNull(), contentDescription = null, contentScale = ContentScale.Crop,
                modifier = (if (blurOn) Modifier.fillMaxSize().blur(28.dp) else Modifier.fillMaxSize()).alpha(0.22f),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.7f to MaterialTheme.colorScheme.background)))
        }
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (page !in GamePage.tabs) page = GamePage.LAUNCH else onBack() }, modifier = Modifier.focusRing(CircleShape)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Text(
                    if (page in GamePage.tabs) game.name else page.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                if (page in GamePage.tabs) {
                    if ((game.store == dev.porthub.store.Store.STEAM || game.store == dev.porthub.store.Store.GOG) && !game.isUnowned) CloudSavesButton(game, recipes, saveStatus)
                    if (withSettings.isNotEmpty()) SettingsCog(false) { page = GamePage.SETTINGS }
                    if (!game.isUnowned) IconButton(onClick = { manage = true }, modifier = Modifier.focusRing(CircleShape)) { Icon(Icons.Filled.MoreVert, "Manage game") }
                }
            }
            androidx.activity.compose.BackHandler(page !in GamePage.tabs) { page = GamePage.LAUNCH }
            Box(Modifier.fillMaxWidth().weight(1f), Alignment.TopCenter) {
                if (inSettings) {
                    LaunchedEffect(Unit) { runCatching { settingsTab.requestFocus() } }
                    GameSettingsPage(game, withSettings, installedRecipes, settingsTab, tabSteps, onSetUp = { startSetup(it) }) { page = GamePage.LAUNCH }
                } else if (page in GamePage.tabs || page == GamePage.SETTINGS) {
                    val about = listed.firstOrNull { it.listed && !it.genre.isNullOrBlank() }
                    LaunchLayout(
                        { StoreArt(game, it) }, game.name, status, listOfNotNull(about?.genre?.replaceFirstChar { it.uppercase() }, about?.publisher).joinToString(" · "),
                        page, { page = it }, page != GamePage.LAUNCH && view == null, action,
                        marks = { SourceMarks(game, port?.takeIf { it.needsGameFiles }, PanelColors.subtle); port?.let { RunnerMark(it, PanelColors.subtle); if (it.supportsMods) ModsPill() } },
                        stores = { StoreLinksRow(remember(game, recipes) { s.storeLinks.of(game, recipes) }) },
                    ) { when (page) { GamePage.DETAILS -> details(); GamePage.STORAGE -> storage(); else -> overview() } }
                } else Column(
                    Modifier.widthIn(max = Dim.column).fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = Dim.portrait).padding(top = 4.dp, bottom = 24.dp),
                ) {
                    (settingUp ?: port)?.let(::setupOf)?.let { SetupChecklist(it, game.name) } ?: Text("Nothing is being set up.")
                }
            }
            HintBar(
                listOfNotNull(
                    "A" to "Select",
                    "B" to "Back",
                    ("LB/RB" to "Tab").takeIf { inSettings || page in GamePage.tabs },
                    ("Start" to "Play").takeIf { page in GamePage.tabs && canPlay },
                )
            )
        }
    } }
}

/** What uninstalling [recipe]'s app takes with it. */
private fun uninstallWarning(recipe: Recipe): String {
    val s = PortHubApp.services
    val pkg = s.installer.knownPackage(recipe)
    val shared = s.recipes.all.any { it.steamAppIds != recipe.steamAppIds && s.installer.knownPackage(it) == pkg }
    return (if (recipe.bridgePackage != null) "Removes the game's app. Your saves stay in Internal storage/PortHub."
        else "Removes ${recipe.name}. Saves the port keeps inside its own app are deleted with it, so export them first if you want them.") +
        (if (shared) " Other games that run in this app stop working too." else "") +
        " Files under Storage stay."
}

/** "1-Click Setup" as a coloured pill. */
@Composable
internal fun LevelPill(level: SetupLevel) {
    val color = when (level) {
        SetupLevel.ONE_CLICK -> MaterialTheme.colorScheme.primary
        SetupLevel.SEMI_AUTO -> Color(0xFFE0B040)
        SetupLevel.MANUAL -> Color(0xFFB07AE0)
    }
    Text(
        level.label,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = color,
        modifier = Modifier.border(1.dp, color, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** "Mod support" as a blue pill: the game's Settings page has a Mods tab. */
@Composable
internal fun ModsPill() = Text(
    "Mod support",
    style = MaterialTheme.typography.labelMedium,
    fontWeight = FontWeight.SemiBold,
    color = ModsInk,
    maxLines = 1,
    modifier = Modifier.border(1.dp, ModsInk, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
)

internal val ModsInk = Color(0xFF7CC4F5)

/** Which computer's version of the game a port takes. */
@Composable
private fun FilesPill(recipe: Recipe) = Text(
    "${recipe.platform.label} files", Modifier.background(PanelColors.item, RoundedCornerShape(50)).padding(horizontal = 9.dp, vertical = 3.dp),
    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = PanelColors.subtle, maxLines = 1,
)

/** What a copy of the game must hold: the version in view, the files on a press. */
@Composable
private fun FileRequirements(recipe: Recipe) {
    var open by rememberSaveable(recipe.id) { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(false) }
    Column {
        IconRow(Icons.Outlined.FolderOpen, "File requirements", "The game's ${recipe.platform.label} version, complete") { open = !open }
        if (open) Column(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp)) {
            RequiredFiles(recipe)
            LinkText("Transfer the game from your PC") { guide = true }
        }
    }
    if (guide) TransferSheet(null) { guide = false }
}

/** "Unverified" as a grey pill: nobody at PortHub has set this port up and played it yet. */
@Composable
internal fun UnverifiedPill() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        "Unverified",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = color,
        modifier = Modifier.border(1.dp, color, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** What PortHub found out about a backup: system, file, and whether it's a dump the port lists. */
@Composable
private fun BackupCard(game: LibraryGame, hasRecipe: Boolean) {
    val m = game.meta
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Your backup · ${dev.porthub.store.Systems.label(m["system"])}", fontWeight = FontWeight.Bold)
            Text(m["path"].orEmpty(), style = MaterialTheme.typography.bodySmall)
            m["titleId"]?.takeIf { it.isNotEmpty() }?.let { Text("Title id $it", style = MaterialTheme.typography.bodySmall) }
            m["sha1"]?.takeIf { it.isNotEmpty() }?.let { Text("SHA-1 $it", style = MaterialTheme.typography.bodySmall) }
            when {
                m["verified"] == "true" -> Text("Supported dump.", color = MaterialTheme.colorScheme.primary)
                hasRecipe && m["kind"] == "n64" -> Text(
                    "Not the port's listed dump (other region or revision). May still work.",
                    color = MaterialTheme.colorScheme.tertiary,
                )
                !hasRecipe -> Text(
                    "Matched by name only. Check the port's README for the version it needs.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The Settings screen setup needs next for [recipe], or null when nothing is missing. */
private fun missingPermissionIntent(ctx: Context, recipe: Recipe): Intent? {
    val s = PortHubApp.services
    val pkgUri = Uri.parse("package:${ctx.packageName}")
    if ((recipe.hadesAudio != null || !s.installer.isInstalled(s.installer.knownPackage(recipe)) ||
            s.actions.missingCompanions(recipe).isNotEmpty()) && !s.installer.canInstall()) {
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
    }
    val writesShared = recipe.needsGameFiles && recipe.data.mode !in listOf("saf", "private")
    if (writesShared && !s.placer.hasAllFilesAccess()) {
        return dev.porthub.ports.FileAccess.settingsIntent(ctx)
    }
    return null
}

@Composable
private fun key(k: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

/** The setup of one installer, a step at a time or all at once. */
@Composable
private fun RecipeCard(
    game: LibraryGame,
    recipe: Recipe,
    actions: Actions,
    onSetUp: () -> Unit,
    onPickBackup: () -> Unit,
    onPickFolder: () -> Unit,
    onExtractIso: () -> Unit,
    onConvert: () -> Unit,
    /** Picks the player's own files of the game; null when this port can't be set up from those. */
    onOwnFiles: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val s = PortHubApp.services
    val isBackup = game.store == dev.porthub.store.Store.BACKUP
    val input = if (isBackup) s.backups.inputFor(recipe) else null
    val gone = input?.pick == "gone"
    val repo = repoOf(recipe)
    val repoUrl = repo?.let { "https://github.com/$it" }
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    val dlJob = jobs[actions.downloadKey(game)]
    val apkJob = jobs[actions.apkKey(recipe)]
    val dataJob = jobs[actions.dataKey(recipe)]
    val setupJob = jobs[actions.setupKey(recipe)]
    val isoJob = jobs[actions.isoKey(recipe)]

    val ownFolders by s.vault.sources.collectAsStateWithLifecycle()
    val own = ownFolders[game.key]?.takeIf { onOwnFiles != null }
    val request = actions.requestFor(recipe, game)
    val downloaded = s.files.isDownloadedFor(game, request) && dlJob?.running != true
    val pkg = s.installer.knownPackage(recipe)
    val installed = s.installer.isInstalled(pkg)
    val inPlace = remember(recipe, apkJob?.running, setupJob?.running) { actions.inPlace(recipe) }
    val placed = dataJob?.let { !it.running && it.error == null } == true
    val branch = actions.branchFor(recipe, game)

    val busy = setupJob?.running == true
    val saving = recipe.hadesAudio != null && jobs[actions.cloudKey(game)]?.running == true
    val setUpEnabled = !gone && !busy && !saving && listOf(dlJob, apkJob, dataJob).none { it?.running == true }
    SectionCard("Setup steps", trailing = {
        if (!gone && recipe.unavailable == null) {
            if (busy) TextButton(onClick = { actions.cancel(game, recipe) }, modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) { Text("Cancel") }
            else OutlinedButton(onClick = onSetUp, enabled = setUpEnabled, modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) { Text(if (s.isInstalled(recipe)) "Set up again" else "Run all") }
        }
    }) {
            if (gone) Text("This port was taken down and can't be installed.", color = MaterialTheme.colorScheme.error)
            // System files from the player's console (keys, BIOS) the port needs, checked against their folder.
            input?.let { SystemRequirements(it.requires) }
            // What the port asks for, from its README (on placeholders it's step 1's text instead).
            if (input != null && input.needs.isNotBlank() && !game.isPlaceholder && recipe.backup == null) {
                Text("Wants: ${input.needs}", style = MaterialTheme.typography.bodySmall)
                val kind = game.meta["kind"].orEmpty()
                val isFolder = kind == "dir" || kind == "switch-dir"
                val mismatch = when {
                    isFolder && !input.picksFolder && input.picksFile -> "Needs a file; your backup is a folder."
                    !isFolder && !input.picksFile && input.picksFolder -> "Needs extracted folders, not a single file."
                    else -> null
                }
                mismatch?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            }

            recipe.unavailable?.let { why ->
                Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (repoUrl != null) OutlinedButton(
                    onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl))) },
                    modifier = Modifier.fillMaxWidth().buttonRing(),
                ) { Text("Open the port's page") }
                return@SectionCard
            }

            if (setupJob != null) {
                val line = setupJob.error?.let { "Setup stopped: $it" } ?: setupJob.message
                if (line.isNotBlank()) Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (setupJob.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                )
            }
            val noFiles = input?.pick == "none"
            if (game.isPlaceholder && !gone && !noFiles) {
                val system = game.meta["system"]
                val openGuide = { repoUrl?.let { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }; Unit }
                when {
                    // The port reads its files from a place of its own, or they're prepared on a computer.
                    // The port reads a fixed folder: PortHub extracts the user's disc image into it.
                    input != null && input.iso && input.extractTo != null -> Step(
                        done = extractedDisc(input.extractTo),
                        title = "1. Extract your disc image",
                        detail = "Extracts to Internal storage/${input.extractTo}. Your ISO isn't changed. ${input.needs}",
                        job = isoJob,
                        onCancel = { s.jobs.cancel(actions.isoKey(recipe)) },
                        button = if (extractedDisc(input.extractTo)) "Extract again" else "Extract from ISO",
                        onClick = onExtractIso,
                        altButton = if (repoUrl != null) "Open guide" else null,
                        onAlt = openGuide,
                    )
                    input != null && input.noPick -> Step(
                        done = false,
                        title = if (input.pick == "pc") "1. Prepare your game files on a computer" else "1. Put your game files in place",
                        detail = input.needs.removePrefix("Prepared on a computer: ").replaceFirstChar { it.uppercase() },
                        job = isoJob,
                        onCancel = { s.jobs.cancel(actions.isoKey(recipe)) },
                        button = if (input.iso) "Extract from ISO" else "Open guide",
                        enabled = input.iso || repoUrl != null,
                        onClick = if (input.iso) onExtractIso else openGuide,
                        altButton = if (input.iso && repoUrl != null) "Open guide" else null,
                        onAlt = openGuide,
                    )
                    else -> {
                        // Unchecked ports: Switch ones differ (file + keys, or extracted folders), so offer both.
                        val file = input?.picksFile ?: true
                        val folder = input?.picksFolder ?: (system == "switch")
                        // Switch ports that only take folders: offer converting an .nsp/.xci with the user's keys.
                        val convertible = system == "switch" && input?.pick == "folder" && s.switchConvert.available()
                        Step(
                            done = false,
                            title = when {
                                file && folder -> "1. Pick your game file or folder"
                                folder -> "1. Pick your game folder"
                                else -> "1. Pick your game file"
                            },
                            detail = (input?.needs?.takeIf { it.isNotBlank() }?.let { needs ->
                                if (convertible) needs + (if (s.switchConvert.hasKeys()) " Have an .nsp/.xci? Convert it below."
                                else " Have an .nsp/.xci? PortHub can convert it with your prod.keys.") else needs
                            }) ?: when (system) {
                                "n64" -> "Your cartridge dump (.z64, .v64 or .n64)"
                                "switch" -> "Your dump: .nsp/.xci with keys, or exefs and romfs folders. See the port's README"
                                else -> "Your ${dev.porthub.store.Systems.label(system)} dump. See the port's README for the format"
                            },
                            button = if (file) "Pick file" else "Pick folder",
                            onClick = if (file) onPickBackup else onPickFolder,
                            job = isoJob,
                            onCancel = { s.jobs.cancel(actions.isoKey(recipe)) },
                            altButton = when {
                                input?.iso == true -> "Extract from ISO"
                                convertible -> "Convert .nsp/.xci"
                                file && folder -> "Pick folder"
                                else -> null
                            },
                            onAlt = when {
                                input?.iso == true -> onExtractIso
                                convertible -> onConvert
                                else -> onPickFolder
                            },
                        )
                    }
                }
            } else if (own != null || game.isUnowned && onOwnFiles != null) Step(
                done = downloaded,
                title = "1. Check and copy your files",
                detail = if (own != null) "From \"${own.name}\". Your own files are only read" else "From the folder or zip you have the game in",
                job = dlJob,
                canCancel = !busy,
                onCancel = { actions.cancel(game, recipe) },
                button = "Choose files",
                enabled = !busy,
                onClick = { onOwnFiles?.invoke() },
                altButton = if (own == null) null else if (game.isUnowned) "Forget these files" else "Use ${game.store.label} instead",
                onAlt = { s.vault.clear(game) },
            ) else if (recipe.needsGameFiles && !game.isPlaceholder) Step(
                done = downloaded,
                title = when {
                    isBackup && s.backups.usedInPlace(game) -> "1. Check your backup"
                    isBackup -> "1. Import your backup"
                    else -> "1. Download game files"
                },
                detail = if (isBackup) {
                    "From ${game.meta["path"]}" + if (game.meta["kind"] == "n64") " (saved as .z64)" else ""
                } else if (game.store == dev.porthub.store.Store.STEAM) {
                    "${recipe.platform.label} depots, branch '$branch'" +
                        (if (!downloaded && s.files.isDownloaded(game)) " (you have ${s.files.record(game)?.request?.label ?: "branch '${s.files.downloadedBranch(game)}'"})" else "")
                } else "${recipe.platform.label} files from ${game.store.label}",
                job = dlJob,
                // Inside Set up the download has no handle of its own: stopping it stops the setup.
                canCancel = !busy,
                onCancel = { actions.cancel(game, recipe) },
                button = when {
                    isBackup && s.backups.usedInPlace(game) -> "Check"
                    isBackup -> if (downloaded) "Import again" else "Import"
                    else -> if (downloaded) "Update / verify" else "Download"
                },
                onClick = { actions.downloadGame(game, recipe) },
                altButton = if (onOwnFiles != null && !busy) "Use my own files" else null,
                onAlt = { onOwnFiles?.invoke() },
            )
            if (recipe.hadesAudio != null) Step(
                done = installed,
                title = "2. Prepare Hades",
                detail = "Install the Android runner and load the Steam files automatically",
                job = apkJob,
                button = "Set up",
                enabled = setUpEnabled && s.installer.canInstall(),
                onClick = { actions.setUp(game, recipe) },
            ) else if (recipe.ownApp) Step(
                // Unity, macOS, Keep Driving, ITB and Godot games: PortHub builds the game's own app here.
                done = installed,
                title = "2. Build the game for Android",
                detail = when {
                    installed -> "Installed: $pkg"
                    recipe.macos != null -> "Runs the game's Mac version with PortHub's macOS runner"
                    recipe.keepDriving != null -> "Runs the Windows version with PortHub's Box64 + DXVK runner"
                    recipe.itb != null -> "Runs the Linux version with PortHub's Box64 + SDL/gl4es/FMOD runner"
                    recipe.godot != null -> "With Godot's Android player, downloaded once from Maven Central"
                    else -> "With Unity's Android player, downloaded once from Unity"
                },
                job = apkJob,
                canCancel = !busy,
                onCancel = { actions.cancel(game, recipe) },
                button = if (installed) "Build again" else "Build",
                enabled = (downloaded || inPlace) && s.installer.canInstall() && s.placer.hasAllFilesAccess(),
                onClick = { actions.buildApp(game, recipe) },
            ) else Step(
                done = installed,
                title = if (recipe.needsGameFiles && !noFiles) "2. Install the port" else "Install the port",
                detail = if (installed) "Installed: $pkg" else if (repo != null) "From GitHub (${repo.substringAfter('/')})" else "From the port's own page",
                job = apkJob,
                button = if (installed) "Reinstall / update" else "Install",
                enabled = !gone && s.installer.canInstall(),
                onClick = { actions.installApk(recipe) },
            )
            if (recipe.hadesAudio == null && !recipe.ownApp && recipe.needsGameFiles && recipe.data.mode != "source" && !(game.isPlaceholder && input?.noPick == true)) Step(
                done = placed,
                title = "3. Put the game files in place",
                detail = "To ${s.placer.destinationLabel(recipe.data)}",
                job = dataJob,
                button = "Copy files",
                enabled = downloaded && (recipe.data.mode == "saf" || s.placer.hasAllFilesAccess()),
                onClick = { actions.placeData(game, recipe) },
            )
            // Semi-automatic: what's left to do inside the port, spelled out.
            val portSteps = if (recipe.automatic || (game.isPlaceholder && input?.noPick == true)) emptyList()
                else dev.porthub.ports.withStorageName(recipe.stepsInPort(), dev.porthub.ports.storageName(ctx))
            if (portSteps.isNotEmpty()) {
                PortSteps(portSteps)
            }
    }
}

/** "1.2 GB" / "830 MB". */
internal fun formatSize(bytes: Long): String =
    if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else if (bytes in 1 until (1L shl 20)) "under 1 MB" else "${bytes shr 20} MB"

@Composable
private fun Step(
    done: Boolean,
    title: String,
    detail: String,
    job: JobState?,
    button: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    altButton: String? = null,
    onAlt: () -> Unit = {},
    onCancel: () -> Unit = {},
    /** Shows Cancel while running even when [job] has no handle of its own (a step run by Set up). */
    canCancel: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val number = title.substringBefore(". ", "1")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StepNumber(number, done)
            FoldedText(detail, Modifier.weight(1f), MaterialTheme.typography.bodySmall) {
                FitText(title.removePrefix("$number. "), fontWeight = FontWeight.SemiBold)
            }
            StepButton(button, enabled && job?.running != true, onClick)
        }
        if (altButton != null) Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onAlt, enabled = enabled && job?.running != true, modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) { Text(altButton) }
        }
        if (job != null) {
            if (job.running) {
                val p = job.progress
                if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                if (job.cancellable || canCancel) Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(modifier = Modifier.buttonRing(), onClick = onCancel) { Text("Cancel") }
                }
            }
            val line = job.error?.let { "Error: $it" } ?: job.message
            if (line.isNotBlank()) {
                Text(
                    line, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (job.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * True when Internal storage/[relative] already holds an extracted Xbox or Xbox 360 disc (default.xbe or
 * default.xex at its top). Needs All files access to see it; without it this is false.
 */
internal fun extractedDisc(relative: String): Boolean =
    java.io.File(android.os.Environment.getExternalStorageDirectory(), relative).list()
        ?.any { it.equals("default.xbe", ignoreCase = true) || it.equals("default.xex", ignoreCase = true) } == true
