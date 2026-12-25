package dev.porthub

import android.app.Application
import dev.porthub.backup.Backups
import dev.porthub.ports.ApkInstaller
import dev.porthub.ports.Catalog
import dev.porthub.ports.DataPlacer
import dev.porthub.ports.RecipeRepository
import dev.porthub.steam.SteamDownloads
import dev.porthub.steam.SteamManager
import dev.porthub.steam.toLibraryGame
import dev.porthub.epic.EpicClient
import dev.porthub.gog.GogClient
import dev.porthub.store.GameFiles
import dev.porthub.store.LibraryGame
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security
import java.util.concurrent.TimeUnit

/** Holds the app-wide singletons. Long jobs run in [appScope] so they survive screen changes. */
class PortHubApp : Application(), coil.ImageLoaderFactory {
    lateinit var services: Services
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        dev.porthub.diagnostics.Log.open(java.io.File(filesDir, "log"))
        CrashReports.install(this)
        CrashReports.logStart(this)
        installFullBouncyCastle()
        dev.porthub.steam.SteamCrypto.preferPlatformAes()
        dev.porthub.steam.LzmaWindows.install()
        dev.porthub.diagnostics.Log.i("PortHubApp", "LZMA windows capped: ${dev.porthub.steam.LzmaWindows.installed()}")
        services = Services(this)
        services.hideAccountNames()
        services.actions.carryOn()
        services.dialogs.notifyWhenAway(services.appScope, services.actions.foreground, services.actions.confirmRequest.map { it?.title })
        // Unity builds left behind when Android killed PortHub mid-build (no build runs this early).
        val waiting = services.journal.waitingApps()
        Thread {
            java.io.File(cacheDir, "unitybuild").listFiles().orEmpty().filter { it !in waiting }.forEach { it.deleteRecursively() }
            services.previousApps.discardAll()
            services.installer.clearOldSessions()
        }.start()
    }

    /**
     * Wikimedia (where most catalog covers live) answers OkHttp's default user agent with 403,
     * so images go out with PortHub's own.
     */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", "PortHub/1.0 (Android port installer)").build())
            }.build()
        }
        .build()

    /**
     * JavaSteam looks crypto up by provider name "BC". Android registers its own stripped-down
     * Bouncy Castle under that name (no SHA-1 since Android 9), which breaks manifest checks.
     * Replace it with the full bcprov we bundle. Added last, so TLS still uses Conscrypt.
     */
    private fun installFullBouncyCastle() {
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())
    }

    companion object {
        lateinit var instance: PortHubApp
            private set
        val services: Services get() = instance.services
    }
}

class Services(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val steam = SteamManager(app, appScope)
    val steamDownloads = SteamDownloads(steam)
    val cloudSaves = dev.porthub.steam.SteamCloudSaves(steam)
    val gog = GogClient(app, http, appScope)
    val gogSaves = dev.porthub.gog.GogCloudSaves(http, java.io.File(app.filesDir, "gog-saves"), access = gog::cloudAccess)
    val epic = EpicClient(app, http, appScope)
    val files = GameFiles(app)
    val builtApps = dev.porthub.ports.BuiltAppStore(java.io.File(app.filesDir, "built-apps"))
    val vault = dev.porthub.vault.Vault(app)
    val originals = dev.porthub.vault.OriginalLists(app, steam, gog, epic)
    val storeLinks by lazy {
        runCatching { dev.porthub.store.StoreLinks.parse(app.assets.open("store_links.json").use { it.readBytes().decodeToString() }) }
            .getOrDefault(dev.porthub.store.StoreLinks())
    }
    val history = dev.porthub.store.PlayHistory(app)
    val shelf = dev.porthub.store.Shelf(app)
    val gameSettings = dev.porthub.ports.GameSettings(app)
    val previousApps = dev.porthub.ports.PreviousApps(java.io.File(app.filesDir, "previous"))

    /**
     * Whether [recipe]'s game is on this device: its port's app and, when that's a runner several games share, the game's own
     * files. Without file access the files can't be seen, so then the app counts.
     */
    fun isInstalled(recipe: dev.porthub.ports.Recipe): Boolean = installer.isInstalled(installer.knownPackage(recipe)) &&
        (recipe.launch == null || !placer.hasAllFilesAccess() || recipe.launch.placed(placer.sharedRoot(), recipe.data.requiredFiles))

    /** Every owned game across the signed-in stores. */
    val recipes = RecipeRepository(app)
    val device = dev.porthub.device.DeviceProfiles(app, appScope).also { d ->
        recipes.runtime = { r -> if (r.unity?.others.isNullOrEmpty()) r else d.runtime(r, gameSettings.runtime(r)).recipe }
        // An installed game always keeps its Play button, whatever the rules say.
        recipes.testedCode = { g, r -> files.tested(g, r.id) == true }
        recipes.blocked = { r -> d.blocked(r)?.takeUnless { isInstalled(r) } }
    }
    val drivers = dev.porthub.device.DriverRegistry(app, device, appScope)
    val credits = dev.porthub.ports.CreditsRepository(app)
    val catalog = Catalog(app, http)
    val backups = Backups(app, recipes, catalog)

    /** Keeps the signed-in stores' names and ids out of logs and reports. */
    fun hideAccountNames() {
        steam.savedAccount?.let(dev.porthub.diagnostics.ReportCleaner::hide)
        appScope.launch { steam.state.collect { if (it is dev.porthub.steam.SteamState.SignedIn) dev.porthub.diagnostics.ReportCleaner.hide(it.account) } }
        appScope.launch { gog.signedIn.collect { dev.porthub.diagnostics.ReportCleaner.hide(gog.userId) } }
        appScope.launch {
            epic.signedIn.collect { listOf(epic.userId, epic.displayName).forEach(dev.porthub.diagnostics.ReportCleaner::hide) }
        }
    }

    /** The user's backups plus a placeholder for each supported console port they haven't added yet. */
    private val consoleGames = combine(backups.library, catalog.ports) { b, _ -> b + backups.placeholders(b) }

    /** Every owned game across the signed-in stores, the user's own backups, and the PC games they chose their own files of. */
    val library: StateFlow<List<LibraryGame>> =
        combine(steam.library, gog.library, epic.library, consoleGames) { s, g, e, b ->
            // Keys must be unique: the library grid crashes on duplicates.
            (s.map { it.toLibraryGame() } + g + e + b).distinctBy { it.key }
        }.combine(vault.sources) { lib, files ->
            val own = if (files.isEmpty()) emptyList() else unownedGames(lib).filter { it.key in files }.map { it.copy(meta = it.meta + ("files" to "true")) }
            (lib + own).sortedBy { it.name.lowercase() }
        }.stateIn(appScope, SharingStarted.Eagerly, emptyList())

    /** Games owned in several stores: the keys of all copies, by the key of each ([dev.porthub.store.GameCopies]). */
    val copies: StateFlow<Map<String, List<String>>> = library.map { dev.porthub.store.GameCopies.of(it, recipes.all) }
        .stateIn(appScope, SharingStarted.Eagerly, emptyMap())

    /** The copy of a game that stands for all of [keys]. */
    fun pickCopy(keys: List<String>, hasPort: (String) -> Boolean): String {
        val games = library.value.associateBy { it.key }
        return dev.porthub.store.GameCopies.pick(
            keys, shelf::chosenAt,
            setUpAt = { k -> journal.records.value.values.filter { it.game == k && it.status == dev.porthub.setup.SetupStatus.DONE }.maxOfOrNull { it.updatedAt } ?: 0L },
            downloaded = { k -> games[k]?.let(files::isDownloaded) == true }, hasPort = hasPort,
        )
    }

    private val uiPrefs = app.getSharedPreferences("library_ui", android.content.Context.MODE_PRIVATE)
    private val _showUnowned = kotlinx.coroutines.flow.MutableStateFlow(uiPrefs.getBoolean("show_unowned", false))
    /** The library's "Games you don't own" switch. */
    val showUnowned: StateFlow<Boolean> = _showUnowned
    fun setShowUnowned(on: Boolean) {
        uiPrefs.edit().putBoolean("show_unowned", on).apply()
        _showUnowned.value = on
    }

    /**
     * With [showUnowned] on, one entry per PC game PortHub has an installer for that isn't in [library], shown greyed
     * out. Worked out from the bundled recipes in memory only while the switch is on: nothing is fetched or stored.
     */
    val unowned: StateFlow<List<LibraryGame>> =
        combine(_showUnowned, library) { on, lib -> if (on) unownedGames(lib) else emptyList() }
            .stateIn(appScope, SharingStarted.Eagerly, emptyList())

    // Discover can browse the catalog independently of the Library preference.
    val discover = library.map { unownedGames(it) }
        .stateIn(appScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun unownedGames(lib: List<LibraryGame>): List<LibraryGame> {
        val ownedIds = lib.mapNotNull { it.steamAppId }.toSet()
        val ownedNames = lib.filter { !it.isPlaceholder }.map { Catalog.normalize(it.name) }.toSet()
        return recipes.all.filter { it.backup == null && it.steamAppIds.isNotEmpty() }
            .groupBy { it.steamAppIds.first() }
            .filter { (_, rs) ->
                rs.none { r -> r.steamAppIds.any { it in ownedIds } } &&
                    rs.none { r -> (listOfNotNull(r.game) + r.aliases).any { n ->
                        val key = Catalog.normalize(n)
                        ownedNames.any { Catalog.sameKey(it, key) }
                    } }
            }
            .map { (appId, rs) ->
                // Recipe names carry the port ("Broforce (BroforceAndroid)"); the plainest one names the game.
                val name = rs.mapNotNull { it.game }.minByOrNull { (if ('(' in it) 1000 else 0) + it.length } ?: rs.first().name
                LibraryGame(
                    store = dev.porthub.store.Store.STEAM,
                    id = appId.toString(),
                    name = name.substringBefore(" (").trim(),
                    imageUrl = rs.firstNotNullOfOrNull { it.cover }
                        ?: "https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/$appId/header.jpg",
                    meta = mapOf("unowned" to "true"),
                )
            }
            .distinctBy { it.key }
    }

    /** Every PC game's pictures, from Steam first whichever store it's from. */
    val art = dev.porthub.store.Artwork(
        app, http, appScope,
        knownApp = { g -> recipes.forGame(g).firstNotNullOfOrNull { it.steamAppIds.firstOrNull() } },
        hasPort = { g -> recipes.forGame(g).isNotEmpty() || catalog.matchesFor(g.name).isNotEmpty() },
    ).also { it.follow(combine(library, unowned) { a, b -> a + b }) }

    val libraryLoading: StateFlow<Boolean> =
        combine(steam.libraryLoading, gog.loading, epic.loading, backups.scanning) { a, b, c, d ->
            a || b || c || d
        }.stateIn(appScope, SharingStarted.Eagerly, false)

    /** Something to show in the library: a signed-in store or a backup folder. */
    val anySignedIn: StateFlow<Boolean> =
        combine(steam.state, gog.signedIn, epic.signedIn, backups.folders, backups.files) { st, g, e, f, files ->
            st is dev.porthub.steam.SteamState.SignedIn || g || e || f.isNotEmpty() || files.isNotEmpty()
        }.stateIn(appScope, SharingStarted.Eagerly, false)

    /** A store is signed in, so PortHub knows what's in that library. */
    val storeConnected: StateFlow<Boolean> = combine(steam.state, gog.signedIn, epic.signedIn) { st, g, e ->
        st is dev.porthub.steam.SteamState.SignedIn || steam.hasSavedLogin || g || e
    }.stateIn(appScope, SharingStarted.Eagerly, false)

    /** Where [game] comes from, as far as PortHub knows; null when it doesn't. */
    fun ownership(game: LibraryGame): String? = dev.porthub.store.Ownership.label(game, storeConnected.value, vault.source(game) != null)

    fun refreshAll() {
        appScope.launch { steam.refreshLibrary() }
        appScope.launch { gog.refreshLibrary() }
        appScope.launch { epic.refreshLibrary() }
        appScope.launch { backups.rescan() }
        appScope.launch { systemFiles.rescan() }
        appScope.launch { catalog.load(forceRefresh = true); backups.rematch() }
    }
    val installer = ApkInstaller(app, http)
    val placer = DataPlacer(app)
    val unityPlayer = dev.porthub.ports.UnityPlayerFiles(app, http)
    val unityClassLibs = dev.porthub.ports.UnityClassLibs(app, http)
    val bridge = dev.porthub.ports.PortBridge(app, appScope)
    val reports = dev.porthub.diagnostics.ReportQueue(java.io.File(app.filesDir, "reports"))
    /** Null in every normal build: then PortHub has nowhere to send a report, and offers no sending. */
    val reportSending = BuildConfig.REPORTS_URL.ifEmpty { null }?.let { dev.porthub.diagnostics.ReportSending(reports, dev.porthub.diagnostics.Gateway(it, http)) }
    val ownPlayReports = dev.porthub.diagnostics.OwnPlayReports(java.io.File(app.filesDir, "play-reports.json"))
    private val community by lazy {
        runCatching { dev.porthub.ports.PortJson.decodeFromString(dev.porthub.diagnostics.CommunityReports.serializer(), app.assets.open("community.json").use { it.readBytes().decodeToString() }) }
            .onFailure { dev.porthub.diagnostics.Log.e("PlayReports", "community.json can't be read", it) }.getOrDefault(dev.porthub.diagnostics.CommunityReports())
    }

    /** What players say about [recipe], for devices like this one first. */
    fun playerWords(recipe: dev.porthub.ports.Recipe): List<String> =
        device.profile.value.let { community.about(recipe.id, it.model, it.gpu, actions.playRelease(recipe)) }
    val journal = dev.porthub.setup.SetupJournal(java.io.File(app.filesDir, "setup"))
    val icons = dev.porthub.ports.GameIcon(steam, http, java.io.File(app.filesDir, "icons"))
    val unityBuilder = dev.porthub.ports.UnityBuilder(app, unityPlayer, unityClassLibs, placer, icons, steamId = { steam.steamId64() }, hostProperties = bridge::hostProperties)
    val macBuilder = dev.porthub.ports.MacBuilder(app, unityBuilder, placer, icons, hostProperties = bridge::hostProperties)
    val godotBuilder = dev.porthub.ports.GodotBuilder(app, unityBuilder, placer, icons, hostProperties = bridge::hostProperties)
    val keepDrivingBuilder = dev.porthub.ports.KeepDrivingBuilder(app, unityBuilder, placer, icons, hostProperties = bridge::hostProperties)
    val itbBuilder = dev.porthub.ports.ItbBuilder(app, unityBuilder, placer, icons, hostProperties = bridge::hostProperties)
    val homeApps = dev.porthub.ports.HomeApps(app, unityBuilder, icons)
    val embedBuilder = dev.porthub.ports.EmbedBuilder(app, unityBuilder, hostProperties = bridge::hostProperties)
    val switchConvert = dev.porthub.backup.SwitchConvert(app)
    val systemFiles = dev.porthub.backup.SystemFiles(app, switchConvert).also { appScope.launch { it.rescan() } }
    val jobs = Jobs()
    val work = dev.porthub.work.Downloads(app)
    val dialogs = SystemDialogs(app)
    val actions = Actions(app)
    val imports = dev.porthub.vault.GameImport(appScope, actions, vault) { files.dir(it) }
    val updater = AppUpdater(app, http, installer, appScope).also { it.checkIfDue(); it.showWhatsNewIfUpdated() }
}
