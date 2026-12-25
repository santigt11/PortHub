package dev.porthub

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.steam.SteamState
import dev.porthub.store.Store
import dev.porthub.ui.buttonRing
import dev.porthub.ui.AccountsScreen
import dev.porthub.ui.GameScreen
import dev.porthub.ui.StoreLoginScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import dev.porthub.ui.LibraryScreen
import dev.porthub.ui.LoginScreen
import dev.porthub.ui.PortHubTheme

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        PortHubApp.services.actions.foreground.value = true
        // A touch game may have been edited in its quick menu: adopt it into the global layout now.
        PortHubApp.services.actions.adoptTouchOnReturn()
    }

    override fun onPause() {
        PortHubApp.services.actions.foreground.value = false
        super.onPause()
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var triggerHeld = 0

    /**
     * Xbox-style pads (the Retroid's built-in controls among them) send L2/R2 as analog axes, not keys: pass a full
     * pull on to the screens as a trigger press.
     */
    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK) && ev.action == android.view.MotionEvent.ACTION_MOVE) {
            val l = maxOf(ev.getAxisValue(android.view.MotionEvent.AXIS_LTRIGGER), ev.getAxisValue(android.view.MotionEvent.AXIS_BRAKE))
            val r = maxOf(ev.getAxisValue(android.view.MotionEvent.AXIS_RTRIGGER), ev.getAxisValue(android.view.MotionEvent.AXIS_GAS))
            val now = when { l > 0.6f -> -1; r > 0.6f -> 1; l < 0.3f && r < 0.3f -> 0; else -> triggerHeld }
            if (now != triggerHeld) {
                triggerHeld = now
                if (now != 0) dev.porthub.ui.Gamepad.trigger(now)
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    /** A game's app asked for its page here (the quick menu's "Game settings"). It can only name itself; nothing is started or changed. */
    private val openApp = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        openApp.value = intent.getStringExtra("porthub_game_app")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openApp.value = intent?.getStringExtra("porthub_game_app")

        val services = PortHubApp.services
        val actions = services.actions
        // Debug builds: `adb shell am start -n dev.porthub/.MainActivity --ez porthub_test_overlay true` shows the step card.
        if (BuildConfig.DEBUG && intent?.getBooleanExtra("porthub_test_overlay", false) == true) {
            StepOverlay.show(this, "CelesteAndroid", StepOverlay.overlaySteps(
                listOf("Open CelesteAndroid with Launch below.", "Tap 'Select game files'.",
                    "Pick Internal storage/PortHub/Celeste and tap 'Use this folder'.")))
        }
        // Debug builds: `--es porthub_cloud_list "70,38400"` logs those games' Steam Cloud file paths (tag
        // SteamCloudSaves), for mapping a port's save folder in a recipe's `saves`.
        if (BuildConfig.DEBUG) intent?.getStringExtra("porthub_cloud_list")?.let { ids ->
            services.appScope.launch {
                for (id in ids.split(',').mapNotNull { it.trim().toIntOrNull() }) {
                    val files = runCatching { services.cloudSaves.list(id) }
                    dev.porthub.diagnostics.Log.i("SteamCloudSaves", "list $id: " + files.fold(
                        { f -> "${f.size} files: " + f.joinToString(" | ") { it.path } }, { "failed: ${it.message}" }))
                }
            }
        }
        // Debug builds: `--es porthub_login GOG` opens that store's sign-in page, signed in or not, to test the page.
        val debugLogin = if (!BuildConfig.DEBUG) null else intent?.getStringExtra("porthub_login")
            ?.takeIf { name -> Store.entries.any { it.name == name } }?.let { "login:$it" }
        // Why PortHub closed last time (if it crashed or was killed): shown until copied or dismissed.
        val crashReport = CrashReports.pending(this)
        val stuck = crashReport != null && CrashReports.stuck(this)

        setContent {
            PortHubTheme {
                var pendingCrash by remember { mutableStateOf(crashReport) }
                var reviewing by remember { mutableStateOf(false) }
                pendingCrash?.let { report ->
                    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                    androidx.compose.material3.AlertDialog(
                        // Only the buttons close it: a stray tap outside mustn't lose the report.
                        onDismissRequest = {},
                        properties = androidx.compose.ui.window.DialogProperties(
                            dismissOnBackPress = false, dismissOnClickOutside = false,
                        ),
                        title = { androidx.compose.material3.Text("PortHub closed unexpectedly last time") },
                        text = {
                            androidx.compose.foundation.layout.Column(
                                androidx.compose.ui.Modifier.heightIn(max = 360.dp)
                                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                            ) {
                                androidx.compose.material3.Text(
                                    (if (stuck) "This happened more than once right after it opened, so PortHub waits for you before it signs in and loads your games. " else "") +
                                        "Report this so the cause can be found. It also stays in Settings. Account names, addresses and file names of yours are left out, but read it before you share it.",
                                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                                )
                                androidx.compose.material3.Text(
                                    report,
                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                )
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(modifier = androidx.compose.ui.Modifier.buttonRing(), onClick = {
                                reviewing = true
                                actions.reviewAppReport(report)
                                CrashReports.dismiss(this@MainActivity)
                                pendingCrash = null
                            }) { androidx.compose.material3.Text("Review and report") }
                            androidx.compose.material3.TextButton(modifier = androidx.compose.ui.Modifier.buttonRing(), onClick = {
                                clipboard.setText(androidx.compose.ui.text.AnnotatedString(report))
                                CrashReports.dismiss(this@MainActivity)
                                pendingCrash = null
                            }) { androidx.compose.material3.Text("Copy report") }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(modifier = androidx.compose.ui.Modifier.buttonRing(), onClick = {
                                CrashReports.dismiss(this@MainActivity)
                                pendingCrash = null
                            }) {
                                androidx.compose.material3.Text("Dismiss")
                            }
                        },
                    )
                }
                if (pendingCrash == null) dev.porthub.ui.WhatsNewDialog()
                dev.porthub.ui.FileBrowser()
                val state by services.steam.state.collectAsStateWithLifecycle()
                val anySignedIn by services.anySignedIn.collectAsStateWithLifecycle()
                // Of StartScreen, or "login:STEAM|GOG|EPIC" | "game:<store>:<id>". The last one shows.
                var pages by rememberSaveable {
                    val hasAccount = services.steam.hasSavedLogin || services.gog.signedIn.value || services.epic.signedIn.value ||
                        services.backups.folders.value.isNotEmpty() || services.backups.files.value.isNotEmpty()
                    mutableStateOf<List<String>>(arrayListOf(debugLogin ?: StartScreen.first(services.device.setupDone, hasAccount)))
                }
                val screen = pages.last()
                fun go(to: String) { pages = StartScreen.open(pages, to) }
                // Android can report one press both as a key and as Back: a page leaves only while it's the one showing.
                fun back() { if (pages.last() == screen) pages = StartScreen.back(pages) }
                fun home() { pages = arrayListOf(StartScreen.LIBRARY) }
                /** To the hub, at its page [to]. */
                fun hub(to: dev.porthub.ui.HubGo.To) { dev.porthub.ui.HubGo.next.value = to; home() }
                val hubState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                var home by rememberSaveable { mutableStateOf(true) }
                val started = remember { mutableStateOf(false) }
                val treeRequest by actions.treeRequest.collectAsStateWithLifecycle()
                val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
                    actions.completeTreeRequest(it)
                }
                val fileRequest by actions.fileRequest.collectAsStateWithLifecycle()
                val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
                    actions.completeFileRequest(it)
                }
                LaunchedEffect(fileRequest) {
                    if (fileRequest != null) {
                        runCatching { filePicker.launch(arrayOf("*/*")) }.onFailure { actions.completeFileRequest(null) }
                    }
                }
                // Notifications only show long work, so ask when the first of it starts.
                val working by remember { services.jobs.state.map { all -> all.any { (key, job) -> job.running && (key.startsWith("setup:") || key.startsWith("dl:")) } } }
                    .collectAsStateWithLifecycle(false)
                LaunchedEffect(working) {
                    if (working && Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                // Setup asks for a folder (e.g. a port's own storage); open the picker right on it.
                LaunchedEffect(treeRequest) {
                    treeRequest?.let { req ->
                        runCatching { treePicker.launch(req.initialUri) }
                            .onFailure { actions.completeTreeRequest(null) }
                    }
                }

                // Setup asks a yes/no (e.g. agreeing to Unity's terms before downloading its player).
                dev.porthub.ui.SaveChoiceDialog()
                dev.porthub.ui.ReportDialog()
                dev.porthub.ui.SystemDialogHelper()
                val confirmRequest by actions.confirmRequest.collectAsStateWithLifecycle()
                confirmRequest?.let { req ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { actions.completeConfirmRequest(false) },
                        title = { androidx.compose.material3.Text(req.title) },
                        text = {
                            androidx.compose.foundation.layout.Column {
                                androidx.compose.material3.Text(req.text)
                                if (req.url != null) androidx.compose.material3.TextButton(modifier = androidx.compose.ui.Modifier.buttonRing(), onClick = {
                                    runCatching {
                                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(req.url)))
                                    }
                                }) { androidx.compose.material3.Text(req.urlLabel ?: req.url) }
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(modifier = androidx.compose.ui.Modifier.buttonRing(), onClick = { actions.completeConfirmRequest(true) }) {
                                androidx.compose.material3.Text(req.confirm)
                            }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(modifier = androidx.compose.ui.Modifier.buttonRing(), onClick = { actions.completeConfirmRequest(false) }) {
                                androidx.compose.material3.Text("Cancel")
                            }
                        },
                    )
                }

                LaunchedEffect(Unit) {
                    if (!started.value) {
                        started.value = true
                        if (stuck) {
                            androidx.compose.runtime.snapshotFlow { pendingCrash }.first { it == null }
                            // The same work may crash it again, so a report that's being gone through comes first.
                            if (reviewing) { actions.reportDraft.first { it != null }; actions.reportDraft.first { it == null } }
                        }
                        launch { CrashReports.settled(this@MainActivity) }
                        services.reportSending?.start(services.appScope)
                        services.steam.resume()
                        launch { services.gog.refreshLibrary() }
                        launch { services.epic.refreshLibrary() }
                        launch { services.backups.rescan() }
                        services.catalog.load()
                        services.backups.rematch()
                    }
                }

                // Finishing Steam sign-in returns to wherever the user came from.
                LaunchedEffect(state) {
                    if (state is SteamState.SignedIn && screen == "login:STEAM") home()
                }
                val asked by openApp.collectAsStateWithLifecycle()
                val owned by services.library.collectAsStateWithLifecycle()
                LaunchedEffect(asked, owned) {
                    val recipe = asked?.let { pkg -> services.recipes.all.firstOrNull { it.bridgePackage == pkg } } ?: return@LaunchedEffect
                    val game = owned.firstOrNull { g -> services.recipes.forGame(g).any { it.id == recipe.id } } ?: return@LaunchedEffect
                    openApp.value = null
                    pages = arrayListOf(StartScreen.LIBRARY, "game:${game.key}")
                }
                val guide by services.device.guideRequested.collectAsStateWithLifecycle()
                LaunchedEffect(guide) { if (guide) { services.device.guideRequested.value = false; pages = arrayListOf(StartScreen.SETUP) } }

                // A check of the player's files opens its page, wherever the files were chosen.
                val check by services.imports.started.collectAsStateWithLifecycle()
                var seen by rememberSaveable { mutableStateOf(0) }
                LaunchedEffect(check) {
                    if (check > seen) go(StartScreen.ADD_CHECK)
                    seen = check
                }
                // Android ended PortHub in between, and the check with it.
                LaunchedEffect(Unit) { if (services.imports.state.value == dev.porthub.vault.ImportState.None && StartScreen.ADD_CHECK in pages) pages = ArrayList(pages.takeWhile { it != StartScreen.ADD_CHECK }) }
                LaunchedEffect(pages) { if (StartScreen.ADD_LIST !in pages) hubState.removeState(StartScreen.ADD_LIST) }

                when {
                    screen == "setup" -> dev.porthub.ui.DeviceSetupScreen(onDone = { how ->
                        if (how == StartScreen.After.BROWSE) dev.porthub.ui.HubGo.next.value = dev.porthub.ui.HubGo.To.DISCOVER
                        pages = StartScreen.afterSetup(how)
                    })
                    screen == "login:STEAM" -> {
                        BackHandler { services.steam.cancelLogin(); back() }
                        LoginScreen(services.steam, state)
                    }
                    screen.startsWith("login:") -> {
                        val store = Store.valueOf(screen.removePrefix("login:"))
                        BackHandler { back() }
                        StoreLoginScreen(store, onDone = { if (anySignedIn) home() else back() })
                    }
                    screen == StartScreen.ACCOUNTS -> {
                        BackHandler { back() }
                        AccountsScreen(onSignIn = { st -> go("login:${st.name}") }, onDone = { back() })
                    }
                    screen == StartScreen.ADD -> {
                        BackHandler { back() }
                        dev.porthub.ui.AddGamesScreen(
                            { back() }, stores = { go(StartScreen.ACCOUNTS) }, files = { go(StartScreen.ADD_FILES) },
                            console = { go(StartScreen.ADD_CONSOLE) }, browse = { hub(dev.porthub.ui.HubGo.To.DISCOVER) },
                        )
                    }
                    screen == StartScreen.ADD_FILES -> {
                        BackHandler { back() }
                        dev.porthub.ui.ImportFilesScreen({ back() }) { go(StartScreen.ADD_LIST) }
                    }
                    screen == StartScreen.ADD_LIST -> hubState.SaveableStateProvider(screen) {
                        BackHandler { back() }
                        dev.porthub.ui.SupportedGamesScreen({ back() }) { go("game:$it") }
                    }
                    screen == StartScreen.ADD_CHECK -> {
                        fun leave() { back(); services.imports.clear() }
                        BackHandler { leave() }
                        dev.porthub.ui.FileCheckScreen(
                            ::leave, list = { go(StartScreen.ADD_LIST) }, storage = { services.imports.clear(); hub(dev.porthub.ui.HubGo.To.STORAGE) },
                            done = { pages = StartScreen.imported(it); services.imports.clear() },
                        )
                    }
                    screen == StartScreen.ADD_CONSOLE -> {
                        BackHandler { back() }
                        dev.porthub.ui.ImportConsoleScreen({ back() }) { hub(dev.porthub.ui.HubGo.To.SYSTEM_FILES) }
                    }
                    screen.startsWith("game:") -> {
                        BackHandler { back() }
                        GameScreen(gameKey = screen.removePrefix("game:"), actions = actions, onBack = { back() }, onOpen = { go("game:$it") })
                    }
                    else -> hubState.SaveableStateProvider("hub") {
                        LibraryScreen(home, { home = it }, onOpen = { go("game:$it") }, onAccounts = { go(StartScreen.ACCOUNTS) }, onAdd = { go(StartScreen.ADD) })
                    }
                }
            }
        }
    }
}
