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
import dev.porthub.ui.AccountsScreen
import dev.porthub.ui.GameScreen
import dev.porthub.ui.StoreLoginScreen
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
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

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
                    android.util.Log.i("SteamCloudSaves", "list $id: " + files.fold(
                        { f -> "${f.size} files: " + f.joinToString(" | ") { it.path } }, { "failed: ${it.message}" }))
                }
            }
        }
        // Debug builds: `--es porthub_login GOG` opens that store's sign-in page, signed in or not, to test the page.
        val debugLogin = if (!BuildConfig.DEBUG) null else intent?.getStringExtra("porthub_login")
            ?.takeIf { name -> Store.entries.any { it.name == name } }?.let { "login:$it" }
        // Why PortHub closed last time (if it crashed or was killed): shown until copied or dismissed.
        val crashReport = CrashReports.pending(this)

        setContent {
            PortHubTheme {
                var pendingCrash by remember { mutableStateOf(crashReport) }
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
                                    "Copy this report and send it so the cause can be found. It also stays on the accounts screen.",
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
                            androidx.compose.material3.TextButton(onClick = {
                                clipboard.setText(androidx.compose.ui.text.AnnotatedString(report))
                                CrashReports.dismiss(this@MainActivity)
                                pendingCrash = null
                            }) { androidx.compose.material3.Text("Copy report") }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                CrashReports.dismiss(this@MainActivity)
                                pendingCrash = null
                            }) {
                                androidx.compose.material3.Text("Dismiss")
                            }
                        },
                    )
                }
                val state by services.steam.state.collectAsStateWithLifecycle()
                val anySignedIn by services.anySignedIn.collectAsStateWithLifecycle()
                // "setup" | "library" | "accounts" | "login:STEAM|GOG|EPIC" | "game:<store>:<id>"
                var screen by rememberSaveable {
                    val hasAccount = services.steam.hasSavedLogin || services.gog.signedIn.value || services.epic.signedIn.value ||
                        services.backups.folders.value.isNotEmpty() || services.backups.files.value.isNotEmpty()
                    mutableStateOf(debugLogin ?: if (hasAccount) "library" else if (!services.device.setupDone) "setup" else "accounts")
                }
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
                // Setup asks for a folder (e.g. a port's own storage); open the picker right on it.
                LaunchedEffect(treeRequest) {
                    treeRequest?.let { req ->
                        runCatching { treePicker.launch(req.initialUri) }
                            .onFailure { actions.completeTreeRequest(null) }
                    }
                }

                // Setup asks a yes/no (e.g. agreeing to Unity's terms before downloading its player).
                dev.porthub.ui.SaveChoiceDialog()
                val confirmRequest by actions.confirmRequest.collectAsStateWithLifecycle()
                confirmRequest?.let { req ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { actions.completeConfirmRequest(false) },
                        title = { androidx.compose.material3.Text(req.title) },
                        text = {
                            androidx.compose.foundation.layout.Column {
                                androidx.compose.material3.Text(req.text)
                                if (req.url != null) androidx.compose.material3.TextButton(onClick = {
                                    runCatching {
                                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(req.url)))
                                    }
                                }) { androidx.compose.material3.Text(req.urlLabel ?: req.url) }
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = { actions.completeConfirmRequest(true) }) {
                                androidx.compose.material3.Text(req.confirm)
                            }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(onClick = { actions.completeConfirmRequest(false) }) {
                                androidx.compose.material3.Text("Cancel")
                            }
                        },
                    )
                }

                LaunchedEffect(Unit) {
                    if (!started.value) {
                        started.value = true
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
                    if (state is SteamState.SignedIn && screen == "login:STEAM") screen = "library"
                }
                val asked by openApp.collectAsStateWithLifecycle()
                val owned by services.library.collectAsStateWithLifecycle()
                LaunchedEffect(asked, owned) {
                    val recipe = asked?.let { pkg -> services.recipes.all.firstOrNull { it.bridgePackage == pkg } } ?: return@LaunchedEffect
                    val game = owned.firstOrNull { g -> services.recipes.forGame(g).any { it.id == recipe.id } } ?: return@LaunchedEffect
                    openApp.value = null
                    screen = "game:${game.key}"
                }
                val firstRun = !anySignedIn && !services.steam.hasSavedLogin
                val guide by services.device.guideRequested.collectAsStateWithLifecycle()
                LaunchedEffect(guide) { if (guide) { services.device.guideRequested.value = false; screen = "setup" } }

                when {
                    screen == "setup" -> dev.porthub.ui.DeviceSetupScreen(onDone = { screen = if (firstRun) "accounts" else "library" })
                    screen == "login:STEAM" -> {
                        BackHandler { services.steam.cancelLogin(); screen = "accounts" }
                        LoginScreen(services.steam, state)
                    }
                    screen.startsWith("login:") -> {
                        val store = Store.valueOf(screen.removePrefix("login:"))
                        BackHandler { screen = "accounts" }
                        StoreLoginScreen(store, onDone = { screen = if (anySignedIn) "library" else "accounts" })
                    }
                    screen == "accounts" || firstRun -> {
                        if (!firstRun) BackHandler { screen = "library" }
                        AccountsScreen(
                            onSignIn = { st -> screen = "login:${st.name}" },
                            onDone = if (firstRun) null else ({ screen = "library" }),
                        )
                    }
                    screen.startsWith("game:") -> {
                        BackHandler { screen = "library" }
                        GameScreen(gameKey = screen.removePrefix("game:"), actions = actions, onBack = { screen = "library" }, onOpen = { screen = "game:$it" })
                    }
                    else -> hubState.SaveableStateProvider("hub") {
                        LibraryScreen(home, { home = it }, onOpen = { screen = "game:$it" }, onAccounts = { screen = "accounts" })
                    }
                }
            }
        }
    }
}
