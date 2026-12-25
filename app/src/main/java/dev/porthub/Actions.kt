package dev.porthub

import dev.porthub.builds.BuildCheck
import dev.porthub.builds.BuildInspector
import dev.porthub.builds.BuildRecord
import dev.porthub.builds.BuildRequest
import dev.porthub.builds.FileEntry
import dev.porthub.builds.StoreBuild
import dev.porthub.builds.WrongBuildException
import dev.porthub.builds.accountKey
import dev.porthub.ports.InstallNotConfirmedException
import dev.porthub.ports.ItbBuilder
import dev.porthub.ports.KeepDrivingBuilder
import dev.porthub.ports.PerfLog
import dev.porthub.ports.GlobalTouch
import dev.porthub.ports.GlobalTouchSync
import dev.porthub.ports.PortBridge
import dev.porthub.ports.PortJson
import dev.porthub.ports.PortStatus
import dev.porthub.setup.BuiltApp
import dev.porthub.setup.Readiness
import dev.porthub.setup.SetupStatus
import dev.porthub.setup.SetupStep
import dev.porthub.steam.isSteamTimeout
import dev.porthub.steam.SteamBuilds
import dev.porthub.store.StoreDownloader
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import dev.porthub.ports.LaunchSpec
import dev.porthub.ports.ApkSource
import dev.porthub.ports.DEFAULT_APK_PATTERN
import dev.porthub.ports.CatalogPort
import dev.porthub.ports.Cabinet
import dev.porthub.ports.DirectXFile
import dev.porthub.ports.DataSpec
import dev.porthub.ports.EsdeExport
import dev.porthub.ports.Recipe
import dev.porthub.ports.HadesSetup
import dev.porthub.ports.HadesSaves
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.steam.rootMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Asks the UI for a yes/no, with an optional link to read first ([url]); [result] gets the answer. */
class ConfirmRequest(
    val title: String,
    val text: String,
    val confirm: String,
    val url: String? = null,
    val urlLabel: String? = null,
    val result: CompletableDeferred<Boolean>,
)

/** Asks the UI to show the system folder picker; [result] gets the chosen tree, or null. */
class TreeRequest(val initialUri: Uri?, val title: String, val result: CompletableDeferred<Uri?>)

/**
 * The steps of setting up a port. Each step can run on its own (the per-step buttons) or as part
 * of [setUp], which chains them and only pauses where Android needs the user (install
 * confirmation, folder picker).
 */
class Actions(private val ctx: Context) {
    internal val foreground = MutableStateFlow(false)
    private val s get() = PortHubApp.services

    private val _treeRequest = MutableStateFlow<TreeRequest?>(null)
    val treeRequest: StateFlow<TreeRequest?> = _treeRequest

    private val _confirmRequest = MutableStateFlow<ConfirmRequest?>(null)
    val confirmRequest: StateFlow<ConfirmRequest?> = _confirmRequest

    /** Called by the UI when the player answers a [ConfirmRequest]. */
    fun completeConfirmRequest(yes: Boolean) {
        _confirmRequest.value?.result?.complete(yes)
        _confirmRequest.value = null
    }

    fun downloadKey(game: LibraryGame) = "dl:${game.key}"
    fun apkKey(recipe: Recipe) = "apk:${recipe.id}"
    fun dataKey(recipe: Recipe) = "data:${recipe.id}"
    fun setupKey(recipe: Recipe) = "setup:${recipe.id}"
    /** What a setup of [recipe] is busy with, from [jobs]: its download, build, copy or home-screen app. */
    fun setupPart(game: LibraryGame, recipe: Recipe, jobs: Map<String, JobState>): JobState? =
        listOf(downloadKey(game), apkKey(recipe), dataKey(recipe), homeKey(recipe)).firstNotNullOfOrNull { k -> jobs[k]?.takeIf { it.running } }
    fun homeKey(recipe: Recipe) = "home:${recipe.id}"
    fun esdeKey() = "esde:export"
    fun isoKey(recipe: Recipe) = "iso:${recipe.id}"
    fun cloudKey(game: LibraryGame) = "cloud:${game.key}"

    enum class SaveAction { IMPORT, EXPORT, RESTORE }

    private fun hadesSaves() = HadesSaves(ctx, s.bridge, s.unityBuilder.signingCertificate())

    fun transferHades(game: LibraryGame, action: SaveAction) {
        require(game.steamAppId == 1145360)
        val key = cloudKey(game)
        launchJob(key, "Hades saves") {
            if (action == SaveAction.EXPORT) return@launchJob hadesSaves().export()
            val restore = action == SaveAction.RESTORE
            val uri = if (restore) pickFile() ?: return@launchJob "Restore cancelled" else null
            val answer = CompletableDeferred<Boolean>()
            _confirmRequest.value = ConfirmRequest(
                if (restore) "Restore this Hades save?" else "Import Hades saves from Steam Cloud?",
                "Matching slots will be replaced. A backup goes to Files → PortHub Saves first. Steam Cloud stays unchanged.",
                if (restore) "Restore" else "Import", result = answer
            )
            if (!answer.await()) return@launchJob "Cancelled"
            if (uri != null) hadesSaves().restore(uri)
            else hadesSaves().fromSteam(s.cloudSaves) { msg -> s.jobs.update(key) { it.copy(message = msg) } }
        }
    }

    /** Both copies of a game's saves changed: the player picks one, or null to leave both. */
    class SaveChoice(val plan: dev.porthub.saves.SavePlan, val canUpload: Boolean, val result: CompletableDeferred<dev.porthub.saves.Side?>)

    private val _saveChoice = MutableStateFlow<SaveChoice?>(null)
    val saveChoice: StateFlow<SaveChoice?> = _saveChoice

    fun completeSaveChoice(side: dev.porthub.saves.Side?) {
        _saveChoice.value?.result?.complete(side)
        _saveChoice.value = null
    }

    private fun gameFolder(game: LibraryGame) =
        game.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "Game${game.steamAppId}" }

    private fun saveBackups(game: LibraryGame, recipe: Recipe) =
        java.io.File(android.os.Environment.getExternalStorageDirectory(), "PortHub/${gameFolder(game)}/Save backups/${recipe.id}")

    /** Scoped to the Steam account, the game, the port and its app: none of them may pass for another's last sync. */
    private fun saveSync(game: LibraryGame, recipe: Recipe): dev.porthub.saves.SaveSync {
        val appId = requireNotNull(game.steamAppId)
        val account = s.steam.steamId64() ?: throw java.io.IOException("Sign in to Steam first")
        val scope = "$account-$appId-${recipe.id}-${s.installer.knownPackage(recipe)}".replace(Regex("[^A-Za-z0-9._-]"), "_")
        return dev.porthub.saves.SaveSync(
            s.cloudSaves, appId, requireNotNull(recipe.saves),
            root = requireNotNull(s.placer.savesDir(recipe)),
            backups = saveBackups(game, recipe),
            state = java.io.File(ctx.filesDir, "save-sync/$scope.json"),
            staging = java.io.File(ctx.cacheDir, "save-sync/$scope"),
        )
    }

    /** Whether the port's saves can be touched now. */
    enum class SaveGate {
        NO_ACCESS, SETTING_UP,
        /** The game is open, if only in the background. */
        OPEN,
        /** It wrote a save moments ago. */
        WRITING,
        /** This port can't say whether it's open, so the player has to. */
        UNKNOWN,
        CLOSED,
    }

    suspend fun saveGate(game: LibraryGame, recipe: Recipe): SaveGate = when {
        !s.placer.hasAllFilesAccess() -> SaveGate.NO_ACCESS
        s.jobs.isRunning(setupKey(recipe)) -> SaveGate.SETTING_UP
        else -> {
            val running = portStatus(recipe)?.running
            val writing = recipe.saves != null && s.steam.steamId64() != null &&
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { saveSync(game, recipe).justWritten() }.getOrDefault(false) }
            when {
                running == true -> SaveGate.OPEN
                writing -> SaveGate.WRITING
                running == null -> SaveGate.UNKNOWN
                else -> SaveGate.CLOSED
            }
        }
    }

    /** Checked again right before saves are read or changed. [SaveGate.UNKNOWN] passes: the panel had the player confirm it. */
    private suspend fun requireSavesFree(game: LibraryGame, recipe: Recipe) {
        throw java.io.IOException(when (saveGate(game, recipe)) {
            SaveGate.NO_ACCESS -> "PortHub needs All files access to reach the saves"
            SaveGate.SETTING_UP -> "Wait for Set up to finish first"
            SaveGate.OPEN -> "The game is open again. Quit it, then try again."
            SaveGate.WRITING -> "The game is still saving. Try again in a few seconds."
            SaveGate.UNKNOWN, SaveGate.CLOSED -> return
        })
    }

    /** Compares the port's saves with Steam Cloud and brings the older side up to date. Only ever started by the player. */
    fun syncSaves(game: LibraryGame, recipe: Recipe, want: dev.porthub.saves.Side? = null) {
        launchJob(cloudKey(game), "Syncing saves") { key ->
            s.steam.awaitOnline()
            val r = saveSync(game, recipe).sync(
                want = want,
                choose = { plan ->
                    val answer = CompletableDeferred<dev.porthub.saves.Side?>()
                    _saveChoice.value = SaveChoice(plan, recipe.saves!!.upload, answer)
                    try { answer.await() } finally { _saveChoice.value = null }
                },
                safe = { requireSavesFree(game, recipe) },
                progress = { m -> s.jobs.update(key) { it.copy(message = m) } },
            ) ?: return@launchJob "Cancelled. Nothing was changed."
            when (r.from) {
                null -> "Saves on this device match Steam Cloud"
                dev.porthub.saves.Side.CLOUD -> "Copied ${r.files} save file(s) from Steam Cloud"
                dev.porthub.saves.Side.DEVICE -> "Sent ${r.files} save file(s) to Steam Cloud"
            } + (r.backup?.let { ". What they replaced is kept under \"${it.name}\"" } ?: "") +
                (if (r.goneFromCloud > 0) ". ${r.goneFromCloud} file(s) on this device are no longer in Steam Cloud; they were left alone" else "")
        }
    }

    /** When the port's saves last matched Steam Cloud: 0 if never, null while signed out of Steam. */
    fun lastSynced(game: LibraryGame, recipe: Recipe): Long? =
        if (s.steam.steamId64() == null) null else runCatching { saveSync(game, recipe).read().syncedAt }.getOrNull()

    fun exportSaves(game: LibraryGame, recipe: Recipe) {
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
        val zip = java.io.File(android.os.Environment.getExternalStorageDirectory(), "PortHub/${gameFolder(game)}/Save exports/$stamp.zip")
        launchJob(cloudKey(game), "Exporting saves") {
            val n = saveSync(game, recipe).export(zip) { requireSavesFree(game, recipe) }
            "Exported $n save file(s) to Internal storage/PortHub/${gameFolder(game)}/Save exports/${zip.name}"
        }
    }

    fun importSaves(game: LibraryGame, recipe: Recipe) {
        launchJob(cloudKey(game), "Importing saves") {
            val uri = pickFile() ?: return@launchJob "Import cancelled"
            val answer = CompletableDeferred<Boolean>()
            _confirmRequest.value = ConfirmRequest(
                "Import these saves?", "Saves with the same name on this device are replaced, and backed up first. Steam Cloud stays as it is.",
                "Import", result = answer,
            )
            if (!answer.await()) return@launchJob "Import cancelled"
            val input = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Can't open that file")
            val kept = input.use { saveSync(game, recipe).import(it) { requireSavesFree(game, recipe) } }
            "Imported the saves" + (kept?.let { ". What they replaced is kept under \"${it.name}\"" } ?: "")
        }
    }

    /** The port's save backups, newest first. */
    fun listSaveBackups(game: LibraryGame, recipe: Recipe): List<java.io.File> =
        saveBackups(game, recipe).listFiles { f -> f.isDirectory }.orEmpty().sortedByDescending { it.name }

    fun restoreSaves(game: LibraryGame, recipe: Recipe, backup: java.io.File) {
        launchJob(cloudKey(game), "Restoring saves") {
            val kept = saveSync(game, recipe).restore(backup) { requireSavesFree(game, recipe) }
            "Restored the saves from ${backup.name}" + (kept?.let { ". What they replaced is kept under \"${it.name}\"" } ?: "")
        }
    }

    /** Keeps a separate copy of the game's cloud files in PortHub/<game>/Steam Cloud. No port reads it. */
    fun copyCloudSaves(game: LibraryGame) {
        val appId = game.steamAppId ?: return
        val mirror = java.io.File(android.os.Environment.getExternalStorageDirectory(), "PortHub/${gameFolder(game)}/Steam Cloud")
        launchJob(cloudKey(game), "Getting Steam Cloud saves") { key ->
            val r = s.cloudSaves.pull(appId, null, mirror) { m -> s.jobs.update(key) { it.copy(message = m) } }
            val where = r.folder.path.removePrefix(android.os.Environment.getExternalStorageDirectory().path).trimStart('/')
            "Copied ${r.copied} Steam Cloud file(s) to Internal storage/$where" +
                (if (r.skipped > 0) ", ${r.skipped} already up to date" else "") +
                (if (r.failed > 0) ", ${r.failed} couldn't be downloaded" else "") +
                (r.backup?.let { ". Replaced files are backed up in ${it.name}" } ?: "")
        }
    }

    /**
     * Converts the user's own .nsp/.xci (plus an optional update) into exefs/romfs folders in [dest] with
     * hactool and their imported keys, then adds that folder as [game]'s backup. Same job key as ISO
     * extraction, so step 1 shows its progress. Result: the folder's path, or null on failure.
     */
    fun convertSwitch(recipe: Recipe, game: LibraryGame, base: java.io.File, update: java.io.File?, dest: java.io.File): CompletableDeferred<String?> {
        val done = CompletableDeferred<String?>()
        val key = isoKey(recipe)
        if (s.jobs.isRunning(key)) return done.apply { complete(null) }
        val label = "Converting ${base.name}"
        s.jobs.set(key, JobState(label, cancellable = true))
        WorkService.start(ctx, label)
        val job = s.appScope.launch {
            try {
                track(key, label) { k ->
                    val msg = s.switchConvert.convert(base, update, dest) { m -> s.jobs.update(k) { it.copy(progress = null, message = m) } }
                    s.backups.addGameFolderPath(dest.path)
                    if (recipe.backup == null) s.backups.assign(dest.path, game.name, game.meta["system"].orEmpty())
                    "$msg. Your .nsp/.xci is unchanged."
                }
                done.complete(dest.path)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) {
                    s.jobs.set(key, JobState(label, null, "Cancelled. Your .nsp/.xci is unchanged.", running = false))
                }
                done.complete(null)
            } finally {
                WorkService.stopIfIdle(ctx)
            }
        }
        s.jobs.attach(key, job)
        return done
    }

    /**
     * Extracts an Xbox / Xbox 360 disc image into [dest] for ports that want the disc's files as a folder,
     * then adds that folder as [game]'s backup. Runs in the app scope (survives leaving the screen); the
     * result is the folder's path, or null if it failed (the error is on the job).
     */
    fun extractIso(recipe: Recipe, game: LibraryGame, iso: java.io.File, dest: java.io.File): CompletableDeferred<String?> {
        val done = CompletableDeferred<String?>()
        val key = isoKey(recipe)
        if (s.jobs.isRunning(key)) return done.apply { complete(null) }
        val label = "Extracting ${iso.name}"
        s.jobs.set(key, JobState(label))
        WorkService.start(ctx, label)
        s.appScope.launch {
            try {
                track(key, label) { k ->
                    val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        dev.porthub.backup.Xiso.extract(iso, dest) { p, m -> s.jobs.update(k) { it.copy(progress = p, message = m) } }
                    }
                    s.backups.addGameFolderPath(dest.path)
                    s.backups.assign(dest.path, game.name, game.meta["system"].orEmpty())
                    "Extracted $n files to ${dest.path}. Your ISO is unchanged."
                }
                done.complete(dest.path)
            } catch (_: Throwable) {
                done.complete(null)
            } finally {
                WorkService.stopIfIdle(ctx)
            }
        }
        return done
    }

    fun branchFor(recipe: Recipe, game: LibraryGame) = s.recipes.chooseBranch(recipe, game.branches, s.gameSettings.branch(recipe))

    /** The versions of [game] the player can choose for [recipe]: those Steam has now. Fewer than two is no choice. */
    fun versions(recipe: Recipe, game: LibraryGame): List<dev.porthub.ports.VersionSpec> =
        if (game.store != Store.STEAM) emptyList()
        else recipe.steam.versions.filter { game.branches.isEmpty() || it.branch in game.branches }.takeIf { it.size > 1 }.orEmpty()

    /** The Steam branch [recipe]'s copy of the game came from, or its download when it has no copy. Null: not known. */
    fun branchInPlace(recipe: Recipe, game: LibraryGame): String? =
        recipe.data.target?.let { s.files.placedBuild(it)?.request?.branch } ?: s.files.downloadedBranch(game)

    /** The build [recipe] needs of [game]. */
    /** [recipe] with the files this device's graphics driver needs. Sync, for UI checks only. */
    private fun fitted(recipe: Recipe) = HadesSetup.fitted(recipe, s.device.profile.value.bc7)

    /**
     * The recipe to use for downloading/building: for Hades, waits for the driver probe and refuses to guess BC7.
     * Computed once per setup/download so every step asks for the same texture package.
     */
    private suspend fun setupRecipe(recipe: Recipe, key: String): Recipe {
        if (recipe.hadesAudio == null) return recipe
        s.jobs.update(key) { it.copy(progress = null, message = "Checking the graphics driver") }
        var profile = s.device.ensureProbed(requireBc7 = true)
        if (profile.bc7 == null) {
            s.jobs.update(key) { it.copy(message = "Checking the graphics driver again") }
            profile = s.device.rescan()
        }
        val bc7 = profile.bc7 ?: error(
            "Couldn't check whether this device's Vulkan driver can read BC7 textures. " +
                "Hades needs that to choose the right texture package. Try again in a moment."
        )
        return HadesSetup.fittedChecked(recipe, bc7)
    }

    fun requestFor(recipe: Recipe, game: LibraryGame) = fitted(recipe).buildRequest(game, branchFor(recipe, game))

    // ------------------------------------------------------------------ one-tap

    /**
     * Download → install (if needed) → copy → launch. The journal records where it is, so a setup that's cut off can say so
     * and carry on. Every step is safe to run again: what's already right isn't downloaded, copied or built twice.
     */
    fun setUp(game: LibraryGame, recipe: Recipe, refreshSteam: Boolean = false) {
        val key = setupKey(recipe)
        launchJob(key, "Setting up ${recipe.name}") { recorded(game, recipe) { runSetUp(game, recipe, refreshSteam, key) } }
    }

    /** Runs [work] as a setup the journal follows. [work] marks it done itself. */
    private suspend fun recorded(game: LibraryGame, recipe: Recipe, work: suspend () -> String): String {
        val journal = s.journal
        journal.begin(recipe.id, game.key, game.name)
        try {
            return work()
        } catch (t: Throwable) {
            // The game itself opening can't fail a setup that's done.
            if (journal[recipe.id]?.status != SetupStatus.DONE) {
                journal.stop(recipe.id, if (t is kotlinx.coroutines.CancellationException) null else t.rootMessage())
            }
            throw t
        }
    }

    /** The port is installed and its files are in place. */
    private fun recordDone(recipe: Recipe) {
        val pkg = s.installer.knownPackage(recipe)
        check(s.installer.isInstalled(pkg)) { "${recipe.name} isn't installed, so it can't be opened. Set up again to install it." }
        s.journal.update(recipe.id) { it.copy(packageName = pkg, signer = s.installer.signer(pkg)) }
        s.journal.done(recipe.id)
    }

    private suspend fun runSetUp(game: LibraryGame, recipe: Recipe, refreshSteam: Boolean, key: String): String {
            val journal = s.journal
            preflight(recipe, key)
            if (recipe.hadesAudio != null) {
                check(game.steamAppId == 1145360)
                (recipe.unavailable ?: HadesSetup.incompatibility(ctx))?.let { error(it) }
            }
            val prepared = setupRecipe(recipe, key)
            var localPlan: dev.porthub.ports.DataPlacer.Plan? = null
            if (recipe.hadesAudio != null) {
                s.jobs.update(key) { it.copy(message = "Looking for downloaded files") }
                val request = prepared.buildRequest(game, branchFor(recipe, game))
                if (!refreshSteam && s.files.isDownloadedFor(game, request)) {
                    val plan = s.placer.plan(s.files.dir(game), prepared.data)
                    if (HadesSetup.canReuse(ctx, plan)) localPlan = plan
                    else s.files.markStarted(game) // Force chunk checks instead of trusting Steam's install record.
                }
            }
            if (recipe.needsGameFiles && localPlan == null) {
                journal.step(recipe.id, SetupStep.ACQUIRE)
                val step1 = if (game.store == Store.BACKUP) "importing your backup" else "downloading from ${game.store.label}"
                val steps = if (recipe.unity != null || recipe.embed != null) 2 else 3
                val message = if (recipe.hadesAudio != null) "Checking the Steam file list" else "Step 1 of $steps: $step1"
                s.jobs.update(key) { it.copy(message = message) }
                track(downloadKey(game), "Downloading ${game.name}") { doDownload(game, recipe, it, prepared) }
            }
            journal.update(recipe.id) { it.copy(build = s.files.record(game)?.fingerprint) }
            if (recipe.macos != null) {
                // macOS games: the files go to shared storage, then PortHub builds the game's app, which runs them there.
                journal.step(recipe.id, SetupStep.PREPARE)
                s.jobs.update(key) { it.copy(message = "Step 2 of 3: putting the game files in place") }
                track(dataKey(recipe), "Moving game files") { doPlaceMac(game, recipe, it) }
                journal.step(recipe.id, SetupStep.BUILD)
                s.jobs.update(key) { it.copy(message = "Step 3 of 3: building ${game.name} for Android") }
                track(apkKey(recipe), "Building ${game.name}") { doMacBuild(game, recipe, it) }
            } else if (recipe.keepDriving != null) {
                // Keep Driving: the files go to shared storage, then PortHub builds its Box64 + DXVK runner app.
                journal.step(recipe.id, SetupStep.PREPARE)
                s.jobs.update(key) { it.copy(message = "Step 2 of 3: putting the game files in place") }
                track(dataKey(recipe), "Moving game files") { doPlaceKeepDriving(game, recipe, it) }
                journal.step(recipe.id, SetupStep.BUILD)
                s.jobs.update(key) { it.copy(message = "Step 3 of 3: building ${game.name} for Android") }
                track(apkKey(recipe), "Building ${game.name}") { doKeepDrivingBuild(game, recipe, it) }
            } else if (recipe.itb != null) {
                // Into the Breach: the files go to shared storage, then PortHub builds its Box64 + SDL/gl4es runner app.
                journal.step(recipe.id, SetupStep.PREPARE)
                s.jobs.update(key) { it.copy(message = "Step 2 of 3: putting the game files in place") }
                track(dataKey(recipe), "Moving game files") { doPlaceItb(game, recipe, it) }
                journal.step(recipe.id, SetupStep.BUILD)
                s.jobs.update(key) { it.copy(message = "Step 3 of 3: building ${game.name} for Android") }
                track(apkKey(recipe), "Building ${game.name}") { doItbBuild(game, recipe, it) }
            } else if (recipe.unity != null) {
                // Unity games: PortHub builds the game's own app on the device (and copies its bundles).
                journal.step(recipe.id, SetupStep.BUILD)
                s.jobs.update(key) { it.copy(message = "Step 2 of 2: building ${game.name} for Android") }
                track(apkKey(recipe), "Building ${game.name}") { doUnityBuild(game, recipe, it) }
            } else if (recipe.hadesAudio != null) {
                journal.step(recipe.id, SetupStep.BUILD)
                s.jobs.update(key) { it.copy(message = "Preparing Hades", setupStep = 1) }
                track(apkKey(recipe), "Preparing Hades") { k ->
                    val root = s.files.dir(game)
                    val plan = localPlan ?: s.placer.plan(root, prepared.data)
                    val apk = HadesSetup.build(ctx, prepared, root, plan, s.embedBuilder, s.icons) { p, m ->
                        s.jobs.update(k) { it.copy(progress = p, message = m) }
                    }
                    try {
                        journal.step(recipe.id, SetupStep.INSTALL)
                        s.jobs.update(k) { it.copy(progress = null, message = "Confirm installation in Android") }
                        s.jobs.update(key) { it.copy(message = "Confirm installation in Android", setupStep = 2, cancellable = false) }
                        check(s.installer.install(apk) == HadesSetup.PACKAGE)
                    } finally {
                        apk.delete()
                    }
                    "Installed Hades"
                }
            } else if (recipe.embed != null) {
                // Ports that import a game built into their APK: the game goes into the port's app, nothing is copied.
                journal.step(recipe.id, SetupStep.BUILD)
                s.jobs.update(key) { it.copy(message = "Step 2 of 2: adding ${game.name} to the port's app") }
                track(apkKey(recipe), "Building ${recipe.name}") { doEmbedBuild(game, recipe, it) }
            } else if (needsInstall(recipe)) {
                journal.step(recipe.id, SetupStep.INSTALL)
                s.jobs.update(key) { it.copy(message = "Step 2 of 3: installing the port") }
                track(apkKey(recipe), "Installing ${recipe.name}") { doInstall(recipe, it) }
            }
            for (app in missingCompanions(recipe)) {
                s.jobs.update(key) { it.copy(message = "Installing ${app.name}, which ${recipe.name} runs in") }
                track(apkKey(app), "Installing ${app.name}") { doInstall(app, it) }
            }
            if (recipe.needsGameFiles && !recipe.ownApp && recipe.embed == null) {
                journal.step(recipe.id, SetupStep.PREPARE)
                s.jobs.update(key) { it.copy(message = "Step 3 of 3: copying game files") }
                track(dataKey(recipe), "Copying game files") { doPlace(game, recipe, it) }
            }
            // Games played inside a shared runner get an app of their own, so they show on the home screen.
            // Declining Android's install dialog only skips that; the game page offers it again.
            if (recipe.launch != null && !hasHomeApp(recipe)) {
                s.jobs.update(key) { it.copy(message = "Adding ${game.name} to the home screen") }
                runCatching { track(homeKey(recipe), "Adding ${game.name} to the home screen") { doHomeApp(game, recipe, it) } }
            }
            if (recipe.hadesAudio != null) {
                s.jobs.update(key) { it.copy(setupStep = 3, message = if (foreground.value) "Opening Hades" else "Return to PortHub to open Hades") }
                foreground.first { it }
            }
            journal.step(recipe.id, SetupStep.LAUNCH)
            // Before opening it: a big game can push PortHub out of memory, which isn't a failed setup.
            recordDone(recipe)
            val launched = launchPort(recipe, game)
            if (recipe.hadesAudio != null) check(launched) { "Could not launch the signed Hades runner" }
            return "Ready" + when {
                recipe.hadesAudio != null -> ""
                recipe.embed != null -> " — the port imports the game the first time it opens"
                recipe.data.mode == "stage" -> " — now follow the steps under \"Finish in the port\""
                recipe.data.mode == "source" -> " — pick ${game.meta["path"]} when the port asks for your game"
                else -> ""
            }
    }

    /** The shared folder [recipe]'s game files go to, as [GameFiles] knows it. */
    private fun sharedTarget(game: LibraryGame, recipe: Recipe): String? =
        if (recipe.unity != null) "PortHub/${folderName(game)}" else recipe.data.target

    fun readiness(game: LibraryGame, recipe: Recipe): Readiness = Readiness.of(
        s.journal[recipe.id], s.installer.signer(s.installer.knownPackage(recipe)),
        placing = sharedTarget(game, recipe)?.let { s.files.placing(it) } != null, automatic = recipe.automatic,
    )

    /** What the game's own app says about itself; null when it has no bridge ([PortBridge]). Only apps PortHub built are asked. */
    suspend fun portStatus(recipe: Recipe): PortStatus? {
        return s.bridge.status(recipe.bridgePackage ?: return null, s.unityBuilder.signingCertificate())
    }

    /** Whether [recipe]'s game can be started without the player's settings, going by its [status]. */
    fun canStartSafe(recipe: Recipe, status: PortStatus?): Boolean = recipe.settings?.usable(recipe).orEmpty().let { options ->
        if (recipe.bridgePackage != null) status?.safe == true && (options.any { status.settings.orEmpty().containsAll(it.runner) } || status.drivers)
        else recipe.launch != null && options.isNotEmpty()
    }

    /**
     * Starts the game once as if the player had changed nothing: PortHub's settings at their defaults and Android's own
     * graphics driver. The settings stay as they are, and so do the game's files and saves. Says in an exception why it can't.
     */
    suspend fun startSafe(recipe: Recipe, game: LibraryGame) {
        val pkg = recipe.bridgePackage
        if (pkg != null) {
            val status = portStatus(recipe)
            check(status?.running != true) { "The game is open. Quit it first." }
            check(canStartSafe(recipe, status) && s.bridge.startSafe(pkg, s.unityBuilder.signingCertificate())) { "The game's app didn't answer. Set it up again to use safe mode." }
        }
        check(launchPort(recipe, game, safe = true)) { "The game couldn't be started." }
    }

    /**
     * Has [recipe]'s app use the driver the player chose. It keeps the one it has when that's the same, so one that failed
     * isn't tried again unless [again]. Null: it's too old for this, or didn't answer.
     */
    suspend fun sendDriver(recipe: Recipe, again: Boolean = false): PortStatus? {
        val pkg = recipe.bridgePackage?.takeIf { recipe.drivers } ?: return null
        val status = portStatus(recipe)?.takeIf { it.drivers } ?: return null
        val want = s.drivers.chosen(recipe)
        if (status.driver == want?.id && !again) return status
        if (!s.bridge.setDriver(pkg, s.unityBuilder.signingCertificate(), want, want?.let(s.drivers::folder))) return null
        return portStatus(recipe)
    }

    /** The game's touch controls, after replacing them with [set] if that's given. Null: its app is too old or didn't answer. */
    suspend fun touch(recipe: Recipe, set: dev.porthub.touch.TouchSettings? = null): dev.porthub.touch.TouchSettings? =
        recipe.bridgePackage?.takeIf { recipe.touch }?.let { s.bridge.touch(it, s.unityBuilder.signingCertificate(), set) }

    // The touch controls belong to PortHub, not to each game: one global layout, kept here and delivered to a
    // game's app when it is opened. Edits made in a game's own quick menu are adopted back here afterwards.
    private val globalTouch = GlobalTouch(ctx)
    @Volatile private var pendingTouchRecipe: Recipe? = null
    @Volatile private var touchAdoptRunning = false

    /**
     * The global touch settings. The first time, a per-game layout the player already made (the first installed
     * game that has one) becomes the global one; after that the global file is the only copy PortHub trusts.
     */
    suspend fun globalTouchSettings(): dev.porthub.touch.TouchSettings {
        if (globalTouch.kept() || globalTouch.migrated) return globalTouch.load()
        val cert = s.unityBuilder.signingCertificate()
        if (cert != null) {
            val standard = dev.porthub.touch.TouchSettings.standard().toJson()
            for (r in s.recipes.all.filter { it.touch }) {
                val pkg = r.bridgePackage ?: continue
                if (!s.installer.isInstalled(s.installer.knownPackage(r))) continue
                val local = s.bridge.touch(pkg, cert) ?: continue
                if (local.toJson() != standard) { globalTouch.save(local); break }
            }
        }
        globalTouch.migrated = true
        return globalTouch.load()
    }

    /**
     * Brings [recipe]'s app and the global layout together before it opens: adopts what was edited in the
     * game, or pushes the global layout into it. Null (and untouched) when the game is open or doesn't answer:
     * opening must never wait on, or fight with, a running game.
     */
    suspend fun syncTouchFor(recipe: Recipe): dev.porthub.touch.TouchSettings? {
        val pkg = recipe.bridgePackage?.takeIf { recipe.touch } ?: return null
        val cert = s.unityBuilder.signingCertificate() ?: return null
        val status = s.bridge.status(pkg, cert) ?: return null
        if (status.running == true) return null
        val global = globalTouchSettings()
        val local = s.bridge.touch(pkg, cert) ?: return global
        val localJson = local.toJson()
        when (GlobalTouchSync.decide(localJson, globalTouch.lastSynced(pkg), global.toJson())) {
            GlobalTouchSync.Action.NONE -> globalTouch.markSynced(pkg, localJson)
            GlobalTouchSync.Action.ADOPT_LOCAL -> { globalTouch.save(local); globalTouch.markSynced(pkg, localJson) }
            GlobalTouchSync.Action.PUSH_GLOBAL ->
                if (s.bridge.touch(pkg, cert, global) != null) globalTouch.markSynced(pkg, global.toJson())
        }
        return globalTouch.load()
    }

    /** Every installed touch game gets the global layout (or hands its in-game edits back). */
    suspend fun syncAllTouch() {
        for (r in s.recipes.all.filter { it.touch }) {
            if (s.installer.isInstalled(s.installer.knownPackage(r))) runCatching { syncTouchFor(r) }
        }
    }

    /** Keeps [settings] as the global layout and delivers it to every installed touch game. Null on success. */
    suspend fun saveGlobalTouch(settings: dev.porthub.touch.TouchSettings): String? =
        if (!globalTouch.save(settings)) "Couldn't keep the layout."
        else { globalTouch.migrated = true; runCatching { syncAllTouch() }.exceptionOrNull()?.message }

    /** Back in PortHub after a touch game: adopt whatever its quick menu changed, once it has closed. */
    fun adoptTouchOnReturn() {
        val recipe = pendingTouchRecipe ?: return
        if (touchAdoptRunning) return
        touchAdoptRunning = true
        s.appScope.launch {
            try { if (syncTouchFor(recipe) != null) pendingTouchRecipe = null }
            catch (_: Throwable) { }
            finally { touchAdoptRunning = false }
        }
    }

    /** Games that can use another driver and are installed. */
    fun driverGames(): List<Recipe> = s.recipes.all.filter { it.drivers && s.installer.isInstalled(s.installer.knownPackage(it)) }

    /** After the default driver changed, or one was removed. */
    suspend fun sendDrivers() = driverGames().forEach { sendDriver(it) }

    /**
     * Starts the port; [game], when known, is remembered as played for the library's Continue row and sorting.
     * A touch game first brings its layout and the global one together (briefly, and never blocking on a
     * provider that doesn't answer), so the layout waiting in its app is the player's current one.
     */
    fun launchPort(recipe: Recipe, game: LibraryGame? = null, safe: Boolean = false): Boolean {
        if (safe || !recipe.touch || recipe.bridgePackage == null) return startPort(recipe, game, safe)
        if (s.installer.knownPackage(recipe) == null) return false
        pendingTouchRecipe = recipe
        s.appScope.launch {
            runCatching { withTimeoutOrNull(4_000) { syncTouchFor(recipe) } }
            withContext(Dispatchers.Main) { startPort(recipe, game, safe) }
        }
        return true
    }

    private fun startPort(recipe: Recipe, game: LibraryGame? = null, safe: Boolean = false): Boolean {
        val pkg = s.installer.knownPackage(recipe) ?: return false
        // A companion is what reads the game files, and only its own first screen asks for access to them.
        val waiting = companions(recipe).mapNotNull(s.installer::knownPackage)
            .firstOrNull { s.installer.isInstalled(it) && !dev.porthub.ports.FileAccess.granted(ctx, it) }
        val start = recipe.start?.takeIf { !it.needsFileAccess || dev.porthub.ports.FileAccess.granted(ctx, pkg) }
        // Runners (PortHub's LÖVE build) are started with the path of the game PortHub prepared.
        val intent = recipe.launch?.let { l ->
            Intent().setClassName(pkg, l.activity)
                .apply {
                    val (extras, flags) = if (safe) launchExtras(recipe, l) to launchFlags(l) else launchSettings(recipe, l)
                    extras.forEach { (k, v) -> putExtra(k, v) }
                    flags.forEach { (k, v) -> putExtra(k, v) }
                }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: waiting?.let { s.installer.launchIntent(it) }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: start?.let { st ->
                Intent().setClassName(pkg, st.activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .apply { st.extras.forEach { (k, v) -> putExtra(k, v) } }
            }
            ?: s.installer.launchIntent(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        if (recipe.hadesAudio != null) {
            val cert = s.unityBuilder.signingCertificate() ?: return false
            if (pkg != HadesSetup.PACKAGE || android.os.Build.VERSION.SDK_INT < 30 ||
                !ctx.packageManager.hasSigningCertificate(pkg, cert, android.content.pm.PackageManager.CERT_INPUT_RAW_X509)) return false
            if (game?.steamAppId == 1145360) {
                val root = HadesSetup.sourceUri(ctx, s.files.dir(game))
                intent.clipData = android.content.ClipData.newRawUri("Hades", root)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            }
        }
        ctx.startActivity(intent)
        if (!safe) s.gameSettings.markApplied(recipe, dev.porthub.ports.GameSettings.LAUNCH)
        game?.let { s.history.played(it.key) }
        // Semi-automatic: float the steps left to do inside the port over it (when the player turned that on).
        if (!recipe.automatic) StepOverlay.show(ctx, recipe.name, StepOverlay.overlaySteps(dev.porthub.ports.withStorageName(recipe.stepsInPort(), dev.porthub.ports.storageName(ctx))))
        return true
    }

    /** What a runner is started with: the path of the game PortHub prepared, and on-screen controls. */
    private fun launchExtras(recipe: Recipe, l: LaunchSpec): Map<String, String> = buildMap {
        put("porthub_game_path", java.io.File(s.placer.sharedRoot(), l.gamePath).path)
        l.touch?.let { put("porthub_touch", it) }
        l.title?.let { put("porthub_title", it) }
        l.layout?.let { put("porthub_layout", it.toString()) }
        // The port's save folder, and the SteamID64 for games that keep saves under it (as Steam Cloud does).
        s.placer.savesDir(recipe)?.let { put("porthub_saves_path", it.path) }
        runCatching { s.steam.client.steamID?.convertToUInt64() }.getOrNull()?.takeIf { it != 0L }
            ?.let { put("porthub_steam_id", it.toString()) }
    }

    /** A runner's boolean extras (Butterscotch reads "porthub_pad_mouse" with getBooleanExtra). */
    private fun launchFlags(l: LaunchSpec): Map<String, Boolean> = buildMap {
        if (l.padMouse) put("porthub_pad_mouse", true)
    }

    /** [launchExtras] and [launchFlags] with the player's settings for the port. */
    private fun launchSettings(recipe: Recipe, l: LaunchSpec): Pair<Map<String, String>, Map<String, Boolean>> {
        val extras = launchExtras(recipe, l).toMutableMap()
        val flags = launchFlags(l).toMutableMap()
        s.gameSettings.apply(recipe, extras, flags)
        return extras to flags
    }

    /** True when [recipe] is played in a shared runner and its home-screen app is installed. */
    fun hasHomeApp(recipe: Recipe) = recipe.launch != null && s.installer.isInstalled(s.homeApps.packageName(recipe))

    /** Installed PortHub apps ES-DE can launch, plus shared-runner games that still need their home-screen app. */
    private fun esdeApps(): Pair<List<EsdeExport.App>, List<String>> {
        val apps = mutableListOf<EsdeExport.App>()
        val needHome = mutableListOf<String>()
        for (recipe in s.recipes.all) {
            val title = recipe.game?.takeIf { it.isNotBlank() } ?: recipe.name
            if (recipe.launch != null) {
                if (!s.installer.isInstalled(s.installer.knownPackage(recipe))) continue
                val home = s.homeApps.packageName(recipe)
                if (!s.installer.isInstalled(home)) {
                    needHome += title
                    continue
                }
                apps += EsdeExport.App(recipe.id, title, home)
            } else {
                val pkg = s.installer.knownPackage(recipe) ?: continue
                if (!s.installer.isInstalled(pkg)) continue
                if (recipe.start == null && s.installer.launchIntent(pkg) == null) continue
                apps += EsdeExport.App(recipe.id, title, pkg, recipe.start?.activity)
            }
        }
        return apps to needHome.distinct()
    }

    /**
     * Lets the player choose an ES-DE system folder (usually ROMs/ports) and writes one `.app`
     * shortcut per installed game, containing the app's package name. ES-DE launches these
     * directly as native ports; `.steam` files don't apply to PortHub's own apps.
     */
    suspend fun exportEsde(): String {
        val (apps, needHome) = withContext(Dispatchers.IO) { esdeApps() }
        val shortcuts = EsdeExport.shortcuts(apps)
        check(shortcuts.isNotEmpty()) {
            if (needHome.isEmpty()) "No PortHub games are installed yet."
            else "Add a shared-runner game to the home screen first, then export it."
        }
        val prefs = ctx.getSharedPreferences("esde", Context.MODE_PRIVATE)
        val initial = prefs.getString("tree", null)?.let { Uri.parse(it) }?.takeIf { uri ->
            ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        }
        val tree = pickFolder("Choose ES-DE's ports folder", initial) ?: return "Export cancelled"
        val persisted = runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.isSuccess
        val count = withContext(Dispatchers.IO) { EsdeExport.write(ctx.contentResolver, tree, shortcuts) }
        if (persisted) prefs.edit().putString("tree", tree.toString()).apply() else prefs.edit().remove("tree").apply()
        return buildString {
            append("Exported $count ES-DE shortcut")
            append(if (count == 1) "" else "s")
            append(" (.app). Rescan ES-DE and pick Native port for Ports.")
            if (needHome.isNotEmpty()) {
                append(" Skipped ${needHome.size} shared-runner game")
                append(if (needHome.size == 1) "" else "s")
                append(": add ")
                append(if (needHome.size == 1) "it" else "them")
                append(" to the home screen first.")
            }
        }
    }

    /** Makes and installs the home-screen app for a game played in a shared runner ([HomeApps]). */
    fun addToHomeScreen(game: LibraryGame, recipe: Recipe) =
        launchJob(homeKey(recipe), "Adding ${game.name} to the home screen") { doHomeApp(game, recipe, it) }

    private suspend fun doHomeApp(game: LibraryGame, recipe: Recipe, key: String): String {
        val launch = requireNotNull(recipe.launch) { "${recipe.name} has its own app" }
        val runner = s.installer.knownPackage(recipe) ?: error("Install ${recipe.name} first")
        s.jobs.update(key) { it.copy(progress = null, message = "Making the ${game.name} app") }
        val (extras, flags) = launchSettings(recipe, launch)
        val apk = s.homeApps.build(recipe, game.name, runner, launch, extras, flags)
        try {
            val pkg = s.homeApps.packageName(recipe)
            // Made by an earlier PortHub install (another signing key): Android only replaces it after an uninstall.
            val cert = s.unityBuilder.signingCertificate()
            if (cert != null && s.installer.signedByOtherKey(pkg, cert)) check(s.installer.uninstall(pkg)) {
                "The old ${game.name} home-screen app wasn't uninstalled"
            }
            s.jobs.update(key) { it.copy(message = "Confirm the install in Android's dialog…") }
            s.installer.install(apk)
            s.gameSettings.markApplied(recipe, dev.porthub.ports.GameSettings.HOME)
        } finally {
            apk.delete()
        }
        return "${game.name} is on the home screen"
    }

    // -------------------------------------------------- the game's settings page

    /**
     * Gives a Unity game's app the settings it keeps itself, so they also count when it's started from the home screen.
     * Returns the ones it follows; null when its app is from before PortHub could do this, and needs Set up again.
     */
    suspend fun sendSettings(recipe: Recipe): Set<String>? {
        val values = s.gameSettings.runner(recipe) ?: return emptySet()
        return s.bridge.configure(recipe.unity!!.packageName, s.unityBuilder.signingCertificate(), values)
    }

    fun cacheKey(recipe: Recipe) = "cache:${recipe.id}"
    fun reportKey(recipe: Recipe) = "report:${recipe.id}"

    /** The game's mods, for games whose mod loader reads a folder PortHub can reach; null for the others. */
    fun mods(game: LibraryGame, recipe: Recipe): dev.porthub.ports.ModFolder? {
        val dir = recipe.mods?.let { java.io.File(s.placer.sharedRoot(), it.dir) }
            ?: recipe.unity?.takeIf { it.mods.isNotEmpty() }?.let { java.io.File(s.unityBuilder.savesDir(folderName(game)), "Mods") }
        return dir?.let { dev.porthub.ports.ModFolder(it) }
    }

    fun modsKey(recipe: Recipe) = "mods:${recipe.id}"

    /** Puts mods into the game's files, for games without a mod loader; null for the others. */
    fun modInstaller(recipe: Recipe): dev.porthub.ports.MistriaMods? {
        val mods = recipe.mods?.takeIf { it.installer == "mistria" } ?: return null
        val root = s.placer.sharedRoot()
        return dev.porthub.ports.MistriaMods(ctx, java.io.File(root, recipe.data.target ?: return null), java.io.File(root, mods.dir))
    }

    fun applyMods(recipe: Recipe) = launchJob(modsKey(recipe), "Putting mods in the game") { key ->
        check(s.placer.hasAllFilesAccess()) { "PortHub needs All files access to change the game's files" }
        modInstaller(recipe)!!.apply { phase -> s.jobs.update(key) { it.copy(message = phase) } }
    }

    /** What PortHub keeps in its own storage to build the port's app again. Never the game's files or saves. */
    private fun buildCache(recipe: Recipe): List<java.io.File> =
        recipe.unity?.let { s.unityBuilder.kept(it) }.orEmpty() +
            listOfNotNull(recipe.embed?.let { s.embedBuilder.baseApk(recipe) }) +
            s.builtApps.list(recipe.id)

    fun buildCacheBytes(recipe: Recipe): Long = buildCache(recipe).sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    fun clearBuildCache(recipe: Recipe) = launchJob(cacheKey(recipe), "Clearing the build cache") { key ->
        check(s.jobs.state.value.none { (k, j) -> k != key && j.running }) { "Wait for PortHub's other work to finish first" }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            buildCache(recipe).forEach { it.deleteRecursively() }
            // Work left by a stopped/failed Mono64 setup and the last unsigned/signed temp APK.
            java.io.File(ctx.filesDir, "unitybuild/${recipe.id}").deleteRecursively()
            java.io.File(ctx.cacheDir, "unitybuild/${recipe.id}.apk").delete()
        }
        "Cleared the build cache. The next build downloads it again."
    }

    /** Writes what's useful in a bug report to the game's PortHub folder: the device, the port, its settings and its last log. */
    fun exportReport(game: LibraryGame, recipe: Recipe) = launchJob(reportKey(recipe), "Making a report") {
        check(s.placer.hasAllFilesAccess()) { "PortHub needs All files access to write the report" }
        val status = portStatus(recipe)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val pkg = s.installer.knownPackage(recipe)
            val version = pkg?.let { runCatching { ctx.packageManager.getPackageInfo(it, 0).versionName }.getOrNull() }
            val record = s.journal.records.value[recipe.id]
            val dir = java.io.File(s.placer.sharedRoot(), "PortHub/${folderName(game)}")
            val log = listOf("last-run.log", "Logs/game.log").map { java.io.File(dir, it) }.firstOrNull { it.isFile }
                ?: if (recipe.hadesAudio != null && pkg != null) hadesSaves().log() else null
            val text = listOfNotNull(
                s.device.report(), "",
                "Game: ${game.name} (${game.store.label})", "Port: ${recipe.name} [${recipe.id}]",
                "App: ${if (version == null) "not installed" else "$pkg $version"}",
                status?.let { "Open: ${it.running ?: "not known"}, storage access: ${it.storage ?: "not known"}, has run: ${it.ran ?: "not known"}" },
                status?.takeIf { it.drivers }?.let { st ->
                    "Graphics driver: " + (st.driver?.let { id -> s.drivers.find(id)?.let { "${it.name} (${it.version})" } ?: id.take(12) } ?: "Android's own") +
                        (st.driverUsed?.let { ", last start used $it" } ?: "") +
                        (st.driverError?.let { ", driver error: $it" } ?: "") + if (st.driverFailed) ", crashed while starting" else ""
                },
                status?.failedAt?.let { "The last start ended in a crash" },
                s.gameSettings.values(recipe).takeIf { it.isNotEmpty() }?.let { v -> "Settings: " + v.entries.joinToString { "${it.key}=${it.value}" } },
                record?.let { "Last setup: ${it.step} ${it.status}" + (it.error?.let { e -> " ($e)" } ?: "") },
                PerfLog.report(ctx, recipe.id).takeIf { it.isNotBlank() }?.let { "\nRecent performance log (ms, battery °C, thermal status):\n" + it },
                log?.let { "\nThe game's last log:\n" + dev.porthub.ports.logTail(it) },
            ).joinToString("\n")
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
            dir.mkdirs()
            java.io.File(dir, "Report $stamp.txt").writeText(dev.porthub.ports.withoutAccounts(text))
            "Saved Internal storage/PortHub/${folderName(game)}/Report $stamp.txt. Read it before you share it."
        }
    }

    // ------------------------------------------------------------- single steps

    fun downloadGame(game: LibraryGame, recipe: Recipe) =
        launchJob(downloadKey(game), "Downloading ${game.name}") { preflight(recipe, it); doDownload(game, recipe, it) }

    fun buildUnity(game: LibraryGame, recipe: Recipe) =
        launchJob(apkKey(recipe), "Building ${game.name}") { key ->
            recorded(game, recipe) {
                preflight(recipe, key)
                s.journal.step(recipe.id, SetupStep.BUILD)
                doUnityBuild(game, recipe, key).also { recordDone(recipe) }
            }
        }

    /** The game page's Build button: puts the downloaded files in place first if they aren't yet. */
    fun buildMac(game: LibraryGame, recipe: Recipe) =
        launchJob(apkKey(recipe), "Building ${game.name}") { key ->
            check(!s.jobs.isRunning(setupKey(recipe)) && !s.jobs.isRunning(dataKey(recipe))) {
                "Set up is still putting the game files in place; it builds the app when that's done"
            }
            recorded(game, recipe) {
                preflight(recipe, key)
                if (!s.macBuilder.isPlaced(recipe)) {
                    s.journal.step(recipe.id, SetupStep.PREPARE)
                    s.jobs.update(key) { it.copy(progress = null, message = "Moving the game files into place") }
                    doPlaceMac(game, recipe, key)
                }
                s.journal.step(recipe.id, SetupStep.BUILD)
                doMacBuild(game, recipe, key).also { recordDone(recipe) }
            }
        }

    /** The game page's Build button for Keep Driving: puts the downloaded files in place first if they aren't yet. */
    fun buildKeepDriving(game: LibraryGame, recipe: Recipe) =
        launchJob(apkKey(recipe), "Building ${game.name}") { key ->
            check(!s.jobs.isRunning(setupKey(recipe)) && !s.jobs.isRunning(dataKey(recipe))) {
                "Set up is still putting the game files in place; it builds the app when that's done"
            }
            recorded(game, recipe) {
                preflight(recipe, key)
                if (!s.keepDrivingBuilder.isPlaced(recipe)) {
                    s.journal.step(recipe.id, SetupStep.PREPARE)
                    s.jobs.update(key) { it.copy(progress = null, message = "Moving the game files into place") }
                    doPlaceKeepDriving(game, recipe, key)
                }
                s.journal.step(recipe.id, SetupStep.BUILD)
                doKeepDrivingBuild(game, recipe, key).also { recordDone(recipe) }
            }
        }

    /** The game page's Build button for Into the Breach: puts the downloaded files in place first if they aren't yet. */
    fun buildItb(game: LibraryGame, recipe: Recipe) =
        launchJob(apkKey(recipe), "Building ${game.name}") { key ->
            check(!s.jobs.isRunning(setupKey(recipe)) && !s.jobs.isRunning(dataKey(recipe))) {
                "Set up is still putting the game files in place; it builds the app when that's done"
            }
            recorded(game, recipe) {
                preflight(recipe, key)
                if (!s.itbBuilder.isPlaced(recipe)) {
                    s.journal.step(recipe.id, SetupStep.PREPARE)
                    s.jobs.update(key) { it.copy(progress = null, message = "Moving the game files into place") }
                    doPlaceItb(game, recipe, key)
                }
                s.journal.step(recipe.id, SetupStep.BUILD)
                doItbBuild(game, recipe, key).also { recordDone(recipe) }
            }
        }

    fun installApk(recipe: Recipe) =
        launchJob(apkKey(recipe), "Installing ${recipe.name}") { key ->
            preflight(recipe, key)
            doInstall(recipe, key).also { missingCompanions(recipe).forEach { app -> doInstall(app, key) } }
        }

    private fun companions(recipe: Recipe): List<Recipe> = recipe.companions.mapNotNull { id -> s.recipes.all.firstOrNull { it.id == id } }

    /** Apps [recipe]'s port runs in that aren't installed. */
    fun missingCompanions(recipe: Recipe): List<Recipe> =
        companions(recipe).filterNot { s.installer.isInstalled(s.installer.knownPackage(it)) }

    fun placeData(game: LibraryGame, recipe: Recipe) =
        launchJob(dataKey(recipe), "Copying game files") { doPlace(game, recipe, it) }

    private val _fileRequest = MutableStateFlow<CompletableDeferred<Uri?>?>(null)
    val fileRequest: StateFlow<CompletableDeferred<Uri?>?> = _fileRequest

    /** Shows the system file picker and waits for the user's choice. */
    suspend fun pickFile(): Uri? {
        val request = CompletableDeferred<Uri?>()
        _fileRequest.value = request
        return request.await()
    }

    fun completeFileRequest(uri: Uri?) {
        _fileRequest.value?.complete(uri)
        _fileRequest.value = null
    }

    /** Shows the system folder picker and waits for the user's choice. */
    suspend fun pickFolder(title: String, initial: Uri? = null): Uri? {
        val request = TreeRequest(initial, title, CompletableDeferred())
        _treeRequest.value = request
        return request.result.await()
    }

    /** Called by the UI when the folder picker returns. */
    fun completeTreeRequest(uri: Uri?) {
        _treeRequest.value?.result?.complete(uri)
        _treeRequest.value = null
    }

    // ------------------------------------------------------------------- bodies

    /**
     * Checks the device before anything big is downloaded. Throws when it certainly can't run [recipe]; asks once when
     * it may not. What a port needs is read from one of its releases, so first look up which one would be installed.
     */
    private suspend fun preflight(recipe: Recipe, key: String) {
        check(portStatus(recipe)?.running != true) {
            "${recipe.game ?: recipe.name} is open. Save and quit it first, so its files and saves aren't changed while it's playing."
        }
        var fit = s.device.check(recipe)
        val installed = s.installer.isInstalled(s.installer.knownPackage(recipe))
        if (!installed && fit.advice.isNotEmpty() && recipe.apk.repo != null) {
            s.jobs.update(key) { it.copy(message = "Checking this device") }
            // Offline or rate-limited: carry on with what's known; the install step looks it up again.
            val release = try { s.installer.resolve(recipe.apk).version } catch (e: java.io.IOException) { null }
            fit = s.device.check(recipe, release)
        }
        check(fit.blocks.isEmpty()) { fit.blocks.joinToString(" ") }
        if (recipe.noSource && !installed && !s.device.acceptedNoSource(recipe)) {
            s.jobs.update(key) { it.copy(progress = null, message = "Waiting for your answer…") }
            val accepted = CompletableDeferred<Boolean>()
            _confirmRequest.value = ConfirmRequest(
                title = "${recipe.name} has no public source",
                text = "Its author shares the app but not its code, so PortHub can't check what's in it. " +
                    "It comes from the author's page, github.com/${recipe.apk.repo}. Install it only if you trust them.",
                confirm = "Install anyway",
                result = accepted,
            )
            check(accepted.await()) { "Not set up: ${recipe.name} has no public source" }
            s.device.acceptNoSource(recipe)
        }
        if (installed || fit.advice.isEmpty() || !s.device.warnings || s.device.wasWarned(recipe, fit)) return
        s.jobs.update(key) { it.copy(progress = null, message = "Waiting for your answer…") }
        val answer = CompletableDeferred<Boolean>()
        _confirmRequest.value = ConfirmRequest(
            title = "${recipe.name} may not work here",
            text = fit.advice.joinToString("\n\n") + "\n\nYou can still set it up and try.",
            confirm = "Set up anyway",
            result = answer,
        )
        check(answer.await()) { "Not set up: it may not work on this device" }
        s.device.markWarned(recipe, fit)
    }

    private suspend fun doDownload(game: LibraryGame, recipe: Recipe, key: String, prepared: Recipe? = null): String = withContext(Dispatchers.IO) {
        val effective = prepared ?: setupRecipe(recipe, key)
        val dir = s.files.settle(game)
        val progress: (Float, String) -> Unit = { p, msg -> s.jobs.update(key) { it.copy(progress = p, message = msg) } }
        val request = effective.buildRequest(game, branchFor(recipe, game))
        when (game.store) {
            Store.STEAM -> {
                val branch = request.branch!!
                // Read before markStarted clears it. Steam's own install record is kept only while the files it describes
                // are still right; without it, every file is checked against Steam's list.
                val intact = intactSteamDownload(game, recipe, request, key)
                s.steamDownloads.download(
                    game.steamAppId!!, dir, effective.steam.os, branch, effective.steam.osArch, effective.steam.depots,
                    files = effective.steam.files,
                    previousRunCompleted = intact, onProgress = progress,
                    onReady = {
                        s.files.markStarted(game)
                        if (recipe.hadesAudio != null) HadesSetup.invalidate(ctx)
                    },
                )
                val build = SteamBuilds.read(dir, effective.steam.files)
                // Without Steam's list the download still works; its files are just all checked again next time.
                if (build == null) android.util.Log.w("PortHub", "Steam's file list for ${game.key} couldn't be read")
                val record = BuildRecord.of(request, build ?: StoreBuild(), accountOf(game), System.currentTimeMillis())
                val damaged = BuildCheck.damaged(record.build.files, contents = false) { locate(game, recipe, record, it) }
                check(damaged.isEmpty()) {
                    "Steam's download finished, but ${damaged.size} files are missing or incomplete (${damaged.first()}). Try again to fetch them."
                }
                if (build != null) removeStale(dir, SteamBuilds.read(dir)?.files)
                s.files.markDone(game, branch, record)
                inspect(game, recipe, record)
                "Downloaded and verified (branch: $branch)"
            }
            Store.GOG, Store.EPIC -> {
                val store: StoreDownloader = if (game.store == Store.GOG) s.gog else s.epic
                check(request.platform in store.platforms) {
                    "${recipe.name} needs the game's ${request.platform.label} build, and PortHub can only download " +
                        "${store.platforms.joinToString { it.label }} files from ${game.store.label}"
                }
                s.files.markStarted(game)
                val build = store.download(game, request, dir, progress)
                removeStale(dir, build.files)
                // Read after the download: signing in again, or a first download since updating, has named the account by now.
                val record = BuildRecord.of(request, build, store.account, System.currentTimeMillis())
                s.files.markDone(game, record = record)
                inspect(game, recipe, record)
                "Downloaded and verified from ${game.store.label}"
            }
            Store.BACKUP -> {
                s.files.markStarted(game)
                val msg = s.backups.import(game, recipe, dir, progress); s.files.markDone(game); msg
            }
        }
    }

    private fun accountOf(game: LibraryGame): String? = when (game.store) {
        Store.STEAM -> s.steam.steamId64()?.let { accountKey(Store.STEAM, it.toString()) }
        Store.GOG -> s.gog.account
        Store.EPIC -> s.epic.account
        Store.BACKUP -> null
    }

    /**
     * Where [path] of [record]'s build is now: in the download, or already moved to where the port reads it, for setups
     * that move the files ([dev.porthub.ports.DataSpec.move]) and were interrupted, or finished before.
     */
    private fun locate(game: LibraryGame, recipe: Recipe, record: BuildRecord, path: String): java.io.File? {
        val file = java.io.File(s.files.dir(game), path)
        val target = recipe.data.target
        if (file.exists() || !recipe.data.move || target == null) return file
        val there = s.files.placing(target) ?: s.files.placedBuild(target)?.fingerprint
        return if (there == record.fingerprint) java.io.File(java.io.File(s.placer.rootFor(recipe.data, s.files.dir(game)), target), path) else file
    }

    /** Deletes what an earlier build left in the download folder, which is PortHub's own: no saves or settings are there. */
    private fun removeStale(dir: java.io.File, files: List<FileEntry>?) {
        if (files.isNullOrEmpty()) return
        val stale = BuildCheck.stale(dir, files)
        stale.forEach { it.delete() }
        if (stale.isNotEmpty()) android.util.Log.i("PortHub", "removed ${stale.size} files of an earlier build from $dir")
    }

    /**
     * Whether the Steam files on the device are still exactly the last finished download for [request]. A download from
     * before PortHub kept records is checked in full once, against the file list Steam sent with it.
     */
    private fun intactSteamDownload(game: LibraryGame, recipe: Recipe, request: BuildRequest, key: String): Boolean {
        if (!s.files.isDownloaded(game)) return false
        val record = s.files.record(game) ?: adoptSteamDownload(game, recipe, request, key) ?: return false
        if (record.build.files.isEmpty()) return false
        val why = BuildCheck.mismatch(record, request, accountOf(game))
            ?: BuildCheck.damaged(record.build.files, contents = false) { locate(game, recipe, record, it) }
                .takeIf { it.isNotEmpty() }?.let { "${it.size} files are missing or changed size" }
        if (why != null) android.util.Log.i("PortHub", "checking every file of ${game.key}: $why")
        return why == null
    }

    /** Gives a finished Steam download without a record one, if every file still matches Steam's list for it. */
    private fun adoptSteamDownload(game: LibraryGame, recipe: Recipe, request: BuildRequest, key: String): BuildRecord? {
        if (s.files.downloadedBranch(game) != request.branch) return null
        val dir = s.files.dir(game)
        val build = SteamBuilds.read(dir, request.files) ?: return null
        if (request.depots.isNotEmpty() && build.manifests.keys != request.depots.map { it.toString() }.toSet()) return null
        val found = BuildInspector.inspect(dir)
        if (found.platforms.isNotEmpty() && request.platform !in found.platforms) return null
        val total = build.files.sumOf { it.size }.coerceAtLeast(1)
        s.jobs.update(key) { it.copy(progress = 0f, message = "Checking the files you already have") }
        val gate = dev.porthub.ports.ProgressGate()
        val damaged = BuildCheck.damaged(build.files, contents = true, onProgress = { done ->
            if (gate.ready(done >= total)) {
                s.jobs.update(key) { it.copy(progress = (done.toFloat() / total).coerceAtMost(1f)) }
            }
        }) { java.io.File(dir, it) }
        s.jobs.update(key) { it.copy(progress = null) }
        if (damaged.isNotEmpty()) {
            android.util.Log.i("PortHub", "old download of ${game.key}: ${damaged.size} files don't match Steam's list")
            return null
        }
        // Whose account it was isn't known, so it isn't claimed.
        return BuildRecord.of(request, build, account = null, savedAt = System.currentTimeMillis())
            .also { s.files.markDone(game, request.branch, it) }
    }

    /** Looks inside the download and throws, saying what's different, unless it's a build [recipe] works with. */
    private fun inspect(game: LibraryGame, recipe: Recipe, record: BuildRecord) {
        val unity = recipe.unity
        val found = BuildInspector.inspect(s.files.dir(game), unity?.dataDir)
        BuildCheck.requirePlatform(found, record.request, game.name)
        if (unity != null) BuildCheck.requireUnity(found, unity.player.version, unity.il2cpp != null, game.name)
        if (recipe.builds.isNotEmpty()) {
            val variant = BuildCheck.match(recipe.builds, record, found, { locate(game, recipe, record, it) }, game.name)
            android.util.Log.i("PortHub", "${recipe.id}: build ${variant.id}")
        }
    }

    /**
     * The download's record, once it's known to be complete and the build [recipe] needs; every step that uses the files
     * asks for it. Null for console backups, whose dumps are checked by their own hashes.
     */
    private suspend fun checkedBuild(game: LibraryGame, recipe: Recipe, key: String): BuildRecord? = withContext(Dispatchers.IO) {
        if (game.store == Store.BACKUP) return@withContext null
        check(s.files.isDownloaded(game)) { "The game files aren't fully downloaded yet. Download them first." }
        val prepared = setupRecipe(recipe, key)
        val request = prepared.buildRequest(game, branchFor(recipe, game))
        val record = s.files.record(game)
            ?: (if (game.store == Store.STEAM) adoptSteamDownload(game, recipe, request, key) else null)
            ?: error("These files were downloaded by an older PortHub and couldn't be checked. Run the download step again: files that are still right aren't downloaded twice.")
        BuildCheck.mismatch(record, request, accountOf(game))?.let {
            throw WrongBuildException("The downloaded files can't be used for ${recipe.name}: $it. Run the download step again to get the right ones.")
        }
        val damaged = BuildCheck.damaged(record.build.files, contents = false) { locate(game, recipe, record, it) }
        check(damaged.isEmpty()) {
            "${damaged.size} downloaded files are missing or incomplete (${damaged.first()}). Run the download step again to fetch them."
        }
        inspect(game, recipe, record)
        record
    }

    /** For [target]: whether a downloaded file is the same in the build copied there last. True when that isn't known. */
    private fun unchangedSince(game: LibraryGame, target: String, record: BuildRecord?): (java.io.File) -> Boolean {
        val before = s.files.placedBuild(target)
        if (record == null || before == null || before.fingerprint == record.fingerprint) return { true }
        val root = s.files.dir(game)
        val old = before.build.files.associate { it.path.lowercase() to it.hash }
        val new = record.build.files.associate { it.path.lowercase() to it.hash }
        return { f -> f.relativeTo(root).invariantSeparatorsPath.lowercase().let { p -> p in new && new[p] == old[p] } }
    }

    /**
     * Builds a Unity game's app on the device from its download ([dev.porthub.ports.UnityBuilder]) and installs it.
     * The first time, Unity's player is downloaded from Unity, after the player agrees to Unity's terms.
     */
    private suspend fun doUnityBuild(game: LibraryGame, recipe: Recipe, key: String): String {
        val spec = requireNotNull(recipe.unity)
        val needsLibs = spec.classLibs?.let { !s.unityClassLibs.isReady(it) } ?: false
        if (!s.unityPlayer.termsAccepted && (!s.unityPlayer.isReady(spec.player) || needsLibs)) {
            s.jobs.update(key) { it.copy(progress = null, message = "Waiting for you to agree to Unity's terms…") }
            val answer = CompletableDeferred<Boolean>()
            _confirmRequest.value = ConfirmRequest(
                title = "Unity's player",
                text = "${game.name} runs on Unity's Android player. PortHub downloads it once from Unity " +
                    "(about ${spec.player.size / (1024 * 1024)} MB) and keeps it on this device only. " +
                    (spec.classLibs?.let {
                        "It also needs Mono's libraries from Unity's Editor: PortHub reads about ${it.download / (1024 * 1024)} MB " +
                            "of the Editor download and keeps 44 MB. "
                    } ?: "") + "It's covered by Unity's terms.",
                confirm = "Agree and download",
                url = "https://unity.com/legal/terms-of-service",
                urlLabel = "Read Unity's terms",
                result = answer,
            )
            check(answer.await()) { "Unity's terms weren't agreed to, so Unity's player wasn't downloaded" }
            s.unityPlayer.termsAccepted = true
        }
        val progress: (Float?, String) -> Unit = { p, m -> s.jobs.update(key) { it.copy(progress = p, message = m) } }
        val record = checkedBuild(game, recipe, key)
        val target = "PortHub/${folderName(game)}"
        val done = "Installed ${game.name}. Its bundles and saves are in Internal storage/PortHub/${folderName(game)}"
        val inputs = buildInputs(game, recipe, record)
        if (installedBefore(recipe, spec.packageName, inputs)) return done
        builtBefore(recipe, spec.packageName, inputs)?.let { apk ->
            installGameApp(game, recipe, spec.packageName, apk, inputs, key)
            return done
        }
        record?.let { s.files.markPlacing(target, it) }
        val apk = s.unityBuilder.build(
            recipe, s.files.dir(game), folderName(game), unchangedSince(game, target, record), progress,
            buildKey = record?.fingerprint.orEmpty(),
        )
        record?.let { s.files.markPlacedBuild(target, it) }
        installGameApp(game, recipe, spec.packageName, apk, inputs, key)
        return done
    }

    /** Moves a macOS game's files into place, marking them complete only once all are there. */
    private suspend fun doPlaceMac(game: LibraryGame, recipe: Recipe, key: String): String {
        s.macBuilder.setPlaced(recipe, false)
        val msg = doPlace(game, recipe, key)
        s.macBuilder.setPlaced(recipe, true)
        return msg
    }

    /** Moves Keep Driving's files into place, marking them complete only once all are there. */
    private suspend fun doPlaceKeepDriving(game: LibraryGame, recipe: Recipe, key: String): String {
        s.keepDrivingBuilder.setPlaced(recipe, false)
        val msg = doPlace(game, recipe, key)
        val required = recipe.data.requiredFiles.ifEmpty { listOf(KeepDrivingBuilder.EXE) }
        val root = s.keepDrivingBuilder.rootDir(recipe)
        s.keepDrivingBuilder.setPlaced(recipe, required.all { java.io.File(root, it).isFile })
        return msg
    }

    /** Moves Into the Breach's files into place, marking them complete only once all are there. */
    private suspend fun doPlaceItb(game: LibraryGame, recipe: Recipe, key: String): String {
        s.itbBuilder.setPlaced(recipe, false)
        val msg = doPlace(game, recipe, key)
        val required = recipe.data.requiredFiles.ifEmpty { listOf(ItbBuilder.EXE) }
        val root = s.itbBuilder.rootDir(recipe)
        s.itbBuilder.setPlaced(recipe, required.all { java.io.File(root, it).isFile })
        return msg
    }

    /** Builds a macOS game's app ([dev.porthub.ports.MacBuilder]) and installs it; the game files are already in place. */
    private suspend fun doMacBuild(game: LibraryGame, recipe: Recipe, key: String): String {
        val spec = requireNotNull(recipe.macos)
        val packageName = requireNotNull(recipe.apk.packageName)
        val progress: (Float?, String) -> Unit = { p, m -> s.jobs.update(key) { it.copy(progress = p, message = m) } }
        val inputs = buildInputs(game, recipe, s.files.record(game))
        val done = "Installed ${game.name}. Its files are in Internal storage/${requireNotNull(recipe.data.target)}, saves in Internal storage/${spec.home}"
        if (installedBefore(recipe, packageName, inputs)) return done
        val apk = builtBefore(recipe, packageName, inputs) ?: s.macBuilder.build(recipe, progress)
        installGameApp(game, recipe, packageName, apk, inputs, key)
        // A new install has none. Not worth failing the setup over: the Graphics settings send it again.
        runCatching { sendDriver(recipe) }
        return done
    }

    /** Builds Keep Driving's Box64 + DXVK app ([dev.porthub.ports.KeepDrivingBuilder]) and installs it. */
    private suspend fun doKeepDrivingBuild(game: LibraryGame, recipe: Recipe, key: String): String {
        val packageName = requireNotNull(recipe.apk.packageName)
        val progress: (Float?, String) -> Unit = { p, m -> s.jobs.update(key) { it.copy(progress = p, message = m) } }
        val inputs = buildInputs(game, recipe, s.files.record(game))
        val done = "Installed ${game.name}. Its files are in Internal storage/${requireNotNull(recipe.data.target)}, " +
            "saves in Internal storage/${requireNotNull(recipe.saves?.target)}"
        if (installedBefore(recipe, packageName, inputs)) {
            runCatching { sendDriver(recipe) }
            return done
        }
        val apk = builtBefore(recipe, packageName, inputs) ?: s.keepDrivingBuilder.build(recipe, progress)
        installGameApp(game, recipe, packageName, apk, inputs, key)
        // A new install has none. Not worth failing the setup over: the Graphics settings send it again.
        runCatching { sendDriver(recipe) }
        return done
    }

    /** Builds Into the Breach's Box64 + SDL/gl4es/FMOD app ([dev.porthub.ports.ItbBuilder]) and installs it. */
    private suspend fun doItbBuild(game: LibraryGame, recipe: Recipe, key: String): String {
        val packageName = requireNotNull(recipe.apk.packageName)
        val progress: (Float?, String) -> Unit = { p, m -> s.jobs.update(key) { it.copy(progress = p, message = m) } }
        val inputs = buildInputs(game, recipe, s.files.record(game))
        val done = "Installed ${game.name}. Its files are in Internal storage/${requireNotNull(recipe.data.target)}, " +
            "saves in Internal storage/${requireNotNull(recipe.saves?.target)}"
        if (installedBefore(recipe, packageName, inputs)) return done
        val apk = builtBefore(recipe, packageName, inputs) ?: s.itbBuilder.build(recipe, progress)
        installGameApp(game, recipe, packageName, apk, inputs, key)
        return done
    }

    /** Everything a game app is made from. The same inputs make the same app, so one that's already built can be used. */
    private fun buildInputs(game: LibraryGame, recipe: Recipe, record: BuildRecord?): String = PortBridge.sha256(
        listOf(PortJson.encodeToString(Recipe.serializer(), recipe), record?.fingerprint, accountOf(game), s.installer.updatedAt(ctx.packageName))
            .joinToString("\n").toByteArray(),
    )

    /** Whether PortHub keeps the signed app built for [recipe] (all own-app runners are small enough to cache). */
    private fun cachesBuild(recipe: Recipe): Boolean =
        recipe.unity?.mono64 != null || recipe.keepDriving != null || recipe.itb != null || recipe.macos != null

    /** Whether Android installed the app after PortHub was cut off waiting for it. */
    private fun installedBefore(recipe: Recipe, packageName: String, inputs: String): Boolean {
        val cert = s.unityBuilder.signingCertificate() ?: return false
        val ours = PortBridge.sha256(cert)
        val cached = s.builtApps.find(recipe.id, packageName, inputs, ours)
        val journalBuilt = s.journal[recipe.id]?.built?.takeIf { it.inputs == inputs && it.packageName == packageName }
        val builtAt = cached?.builtAt ?: journalBuilt?.builtAt ?: return false
        if (!s.installer.isInstalled(packageName)) return false
        if (s.installer.updatedAt(packageName) < builtAt || s.installer.signer(packageName) != ours) return false
        s.installer.rememberPackage(recipe.id, packageName)
        forgetBuilt(recipe)
        return true
    }

    /** The app built last time (persistent cache or unconfirmed install), when it's still the right one. */
    private suspend fun builtBefore(recipe: Recipe, packageName: String, inputs: String): java.io.File? = withContext(Dispatchers.IO) {
        s.journal[recipe.id]?.built?.let { built ->
            val apk = java.io.File(built.path)
            if (built.inputs == inputs && built.packageName == packageName && apk.isFile && s.installer.sha256(apk) == built.sha256) return@withContext apk
            forgetBuilt(recipe)
        }
        val cert = s.unityBuilder.signingCertificate() ?: return@withContext null
        val signer = PortBridge.sha256(cert)
        val cached = s.builtApps.find(recipe.id, packageName, inputs, signer) ?: return@withContext null
        val apk = s.builtApps.apk(recipe.id)
        if (s.installer.sha256(apk) == cached.sha256) apk else {
            s.builtApps.forget(recipe.id)
            null
        }
    }

    private fun forgetBuilt(recipe: Recipe) {
        s.journal[recipe.id]?.built?.let { java.io.File(it.path).delete() }
        s.journal.update(recipe.id) { it.copy(built = null) }
    }

    /**
     * Installs a game app PortHub built and signed, replacing one signed by an earlier install. The signed APK is
     * kept in [s].builtApps for an unchanged rebuild; a build whose dialog went unanswered stays in the journal.
     */
    private suspend fun installGameApp(game: LibraryGame, recipe: Recipe, packageName: String, apk: java.io.File, inputs: String, key: String) {
        s.journal.step(recipe.id, SetupStep.INSTALL)
        val cachePath = s.builtApps.apk(recipe.id).absolutePath
        val fromCache = apk.absolutePath == cachePath
        var apkSha: String? = null
        if (!fromCache && s.journal[recipe.id]?.status == SetupStatus.RUNNING) {
            apkSha = withContext(Dispatchers.IO) { s.installer.sha256(apk) }
            s.journal.update(recipe.id) { it.copy(built = BuiltApp(apk.path, apkSha, packageName, inputs, System.currentTimeMillis())) }
        }
        var keep = fromCache
        var notConfirmed = false
        try {
        // The signing key lives in this device's keystore, so a reinstalled PortHub (or one restored to a new device)
        // signs with a new key, and Android won't update the game app signed with the old one. It has to be
        // uninstalled first. Saves are in shared storage, so they're kept.
        val cert = s.unityBuilder.signingCertificate()
        if (cert != null && s.installer.signedByOtherKey(packageName, cert)) {
            s.jobs.update(key) { it.copy(progress = null, message = "Waiting for you to remove the old ${game.name} app…") }
            val answer = CompletableDeferred<Boolean>()
            _confirmRequest.value = ConfirmRequest(
                title = "Replace the old ${game.name} app",
                text = "The ${game.name} app on this device was built by an earlier PortHub install, so Android won't " +
                    "update it. Uninstall it, then PortHub installs the new one. Saves in " +
                    "Internal storage/PortHub/${folderName(game)} are kept.",
                confirm = "Uninstall the old app",
                result = answer,
            )
            check(answer.await()) { "The old ${game.name} app is still installed, so the new one couldn't be installed" }
            check(s.installer.uninstall(packageName)) { "The old ${game.name} app wasn't uninstalled" }
        }
        s.jobs.update(key) { it.copy(progress = null, message = "Confirm the install in Android's dialog…") }
        val installStarted = System.currentTimeMillis()
        val pkg = s.installer.install(apk)
        s.installer.rememberPackage(recipe.id, pkg)
        val signer = cert?.let(PortBridge::sha256)
        if (signer != null && cachesBuild(recipe) && !fromCache) {
            val sha = apkSha ?: withContext(Dispatchers.IO) { s.installer.sha256(apk) }
            if (withContext(Dispatchers.IO) { s.builtApps.commit(recipe.id, packageName, inputs, signer, apk, sha, installStarted) } != null) keep = true
        }
        } catch (e: InstallNotConfirmedException) {
            notConfirmed = true
            if (!fromCache) keep = s.journal[recipe.id]?.built != null
            throw e
        } finally {
            if (notConfirmed) {
                if (!fromCache && !keep) {
                    apk.delete()
                    forgetBuilt(recipe)
                }
            } else {
                forgetBuilt(recipe)
                if (!keep) apk.delete()
            }
        }
    }

    // ------------------------------------------------------------ embedded game

    fun slimKey(recipe: Recipe) = "slim:${recipe.id}"
    private val embedPrefs get() = ctx.getSharedPreferences("embedded", android.content.Context.MODE_PRIVATE)

    /** Bytes of game inside [recipe]'s installed port app (PortHub's build with the game embedded), or 0. */
    fun embeddedBytes(recipe: Recipe): Long {
        if (recipe.embed == null) return 0
        val pkg = s.installer.knownPackage(recipe) ?: return 0
        val cert = s.unityBuilder.signingCertificate() ?: return 0
        if (!s.installer.isInstalled(pkg) || s.installer.signedByOtherKey(pkg, cert)) return 0
        return embedPrefs.getLong(recipe.id, 0)
    }

    /** Replaces the port app with the same app minus the embedded game ([dev.porthub.ports.EmbedBuilder]); its data stays. */
    fun removeEmbeddedCopy(recipe: Recipe) =
        launchJob(slimKey(recipe), "Freeing space in ${recipe.name}") { key ->
            val progress: (Float?, String) -> Unit = { p, m -> s.jobs.update(key) { it.copy(progress = p, message = m) } }
            if (!s.embedBuilder.baseApk(recipe).isFile) downloadBaseApk(recipe, key)
            val apk = s.embedBuilder.build(recipe, emptyList(), progress)
            try {
                s.jobs.update(key) { it.copy(progress = null, message = "Confirm the update in Android's dialog…") }
                s.installer.install(apk)
            } finally {
                apk.delete()
            }
            embedPrefs.edit().remove(recipe.id).apply()
            "Removed the game copy inside ${recipe.name}; the game it imported and your saves are kept"
        }

    private suspend fun downloadBaseApk(recipe: Recipe, key: String) {
        val apk = s.installer.resolve(recipe.apk)
        s.jobs.update(key) { it.copy(progress = null, message = "Downloading ${apk.fileName} ${apk.version}") }
        val file = s.installer.download(apk) { p -> s.jobs.update(key) { it.copy(progress = p) } }
        val base = s.embedBuilder.baseApk(recipe)
        file.copyTo(base, overwrite = true)
        file.delete()
    }

    /**
     * Builds [recipe]'s port app with [game] inside ([dev.porthub.ports.EmbedBuilder]) and installs it; the port
     * imports the game the first time it opens. An install of the port signed by someone else (its own release)
     * has to be uninstalled first, which deletes its data, so the player is asked.
     */
    private suspend fun doEmbedBuild(game: LibraryGame, recipe: Recipe, key: String): String {
        val spec = requireNotNull(recipe.embed)
        checkedBuild(game, recipe, key)
        val plan = s.placer.plan(s.files.dir(game), recipe.data)
        check(plan.missing.isEmpty()) { "Missing ${plan.missing.joinToString()}. Is the download complete?" }
        val files = s.embedBuilder.embedded(plan, spec)
        val bytes = files.sumOf { it.first.length() }
        // The unsigned build and the signed copy exist together for a moment.
        val free = ctx.cacheDir.usableSpace
        check(free > bytes * 2 + (200L shl 20)) {
            "Needs about ${(bytes * 2) shr 30} GB free to build ${recipe.name}; there's ${free shr 30} GB"
        }
        downloadBaseApk(recipe, key)
        val pkg = requireNotNull(s.installer.packageNameOf(s.embedBuilder.baseApk(recipe))) { "Not a valid APK" }
        val progress: (Float?, String) -> Unit = { p, m -> s.jobs.update(key) { it.copy(progress = p, message = m) } }
        val apk = s.embedBuilder.build(recipe, files, progress)
        try {
            val cert = s.unityBuilder.signingCertificate()
            if (cert != null && s.installer.signedByOtherKey(pkg, cert)) {
                s.jobs.update(key) { it.copy(progress = null, message = "Waiting for you to replace ${recipe.name}…") }
                val answer = CompletableDeferred<Boolean>()
                _confirmRequest.value = ConfirmRequest(
                    title = "Replace ${recipe.name}",
                    text = "${recipe.name} is already installed from its own release, so Android won't let PortHub's " +
                        "build replace it until it's uninstalled. Uninstalling deletes its saves: if you've played, " +
                        "cancel, open it and use Backup saves first, then Import PC saves after setup.",
                    confirm = "Uninstall and continue",
                    result = answer,
                )
                check(answer.await()) { "${recipe.name} is still installed, so PortHub's build couldn't be installed" }
                check(s.installer.uninstall(pkg)) { "${recipe.name} wasn't uninstalled" }
            }
            s.jobs.update(key) { it.copy(progress = null, message = "Confirm the install in Android's dialog…") }
            s.installer.install(apk)
            s.installer.rememberPackage(recipe.id, pkg)
            embedPrefs.edit().putLong(recipe.id, bytes).apply()
        } finally {
            apk.delete()
        }
        return "Installed ${recipe.name} with ${game.name} inside; it imports the game the first time it opens" + afterPlaced(game)
    }

    fun folderName(game: LibraryGame) =
        game.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "Game${game.id}" }

    private suspend fun doInstall(recipe: Recipe, key: String): String {
        val apk = s.installer.resolve(recipe.apk)
        s.jobs.update(key) { it.copy(message = "Downloading ${apk.fileName} ${apk.version}") }
        val file = s.installer.download(apk) { p -> s.jobs.update(key) { it.copy(progress = p) } }
        recipe.apk.packageName?.let { expected ->
            val found = s.installer.packageNameOf(file)
            check(found == expected) { file.delete(); "${apk.fileName} is ${found ?: "not an app"}, not $expected, so it wasn't installed" }
        }
        val ready = recipe.apk.patch?.let { patched(it, file, recipe, key) } ?: file
        try {
            replaceOtherKey(recipe, ready, key)
            s.jobs.update(key) { it.copy(progress = null, message = "Confirm the install in Android's dialog…") }
            val pkg = s.installer.install(ready)
            s.installer.rememberPackage(recipe.id, pkg)
            return "Installed $pkg"
        } finally {
            ready.delete()
            file.delete()
        }
    }

    /** False when [recipe]'s app is installed, unless it's the author's own copy of one that PortHub fixes. */
    private fun needsInstall(recipe: Recipe): Boolean {
        val pkg = s.installer.knownPackage(recipe)
        if (pkg == null || !s.installer.isInstalled(pkg)) return true
        return recipe.apk.patch != null && (s.unityBuilder.signingCertificate()?.let { s.installer.signedByOtherKey(pkg, it) } ?: true)
    }

    /** The author's APK with PortHub's fix in it, signed with PortHub's own key. */
    private suspend fun patched(patch: dev.porthub.ports.ApkPatch, file: java.io.File, recipe: Recipe, key: String): java.io.File = withContext(Dispatchers.IO) {
        s.jobs.update(key) { it.copy(progress = null, message = "Fixing ${recipe.name}…") }
        check(s.installer.sha256(file) == patch.sha256) {
            file.delete()
            "${file.name} isn't the version PortHub's fix was made for, so it wasn't installed"
        }
        patch.apply(file)
        patch.dex?.let { name -> patch.addDex(file, s.unityBuilder.portAsset(name)) }
        java.io.File(file.parentFile, "fixed-${file.name}").also { s.unityBuilder.sign(file, it) }
    }

    /**
     * Android won't replace the author's copy of a port with one PortHub fixed, or the other way round: they're signed
     * with different keys. The old one has to be uninstalled, which deletes its data, so the player is asked.
     */
    private suspend fun replaceOtherKey(recipe: Recipe, apk: java.io.File, key: String) {
        val pkg = s.installer.packageNameOf(apk) ?: return
        val cert = s.unityBuilder.signingCertificate() ?: return
        if (!s.installer.isInstalled(pkg) || s.installer.signedByOtherKey(pkg, cert) != (recipe.apk.patch != null)) return
        s.jobs.update(key) { it.copy(progress = null, message = "Waiting for you to replace ${recipe.name}…") }
        val answer = CompletableDeferred<Boolean>()
        _confirmRequest.value = ConfirmRequest(
            title = "Replace ${recipe.name}",
            text = (if (recipe.apk.patch != null) "The author's own version of ${recipe.name} is installed. "
                else "The version of ${recipe.name} that PortHub fixed is installed. ") +
                "Android can't update one to the other, so it has to be uninstalled first. That deletes its saves and " +
                "the game files it imported.",
            confirm = "Uninstall and continue",
            result = answer,
        )
        check(answer.await()) { "${recipe.name} wasn't changed" }
        check(s.installer.uninstall(pkg)) { "${recipe.name} wasn't uninstalled" }
    }

    private suspend fun doPlace(game: LibraryGame, recipe: Recipe, key: String): String {
        if (recipe.data.mode == "source") {
            // Big console dumps (Switch) are used where they are; the port's own importer reads them.
            return "Nothing to copy: pick ${game.meta["path"]} when the port asks"
        }
        val record = checkedBuild(game, recipe, key)
        val target = recipe.data.target.orEmpty()
        // checkedBuild found every file, so ones not in the download were moved into place by an earlier run.
        val resumed = recipe.data.move && record != null &&
            record.fingerprint == (s.files.placing(target) ?: s.files.placedBuild(target)?.fingerprint)
        val found = s.placer.plan(s.files.dir(game), recipe.data).let { if (resumed) it.copy(missing = emptyList()) else it }
        val dlc = dlcList(game, recipe)
        val plan = if (dlc?.file == null) found else found.copy(files = found.files + (dlc.file to recipe.data.ownedDlc!!.file))
        if (resumed && plan.files.isEmpty()) {
            s.files.markPlacedBuild(target, record!!)
            return "The game files are already in place"
        }
        // Some missing files may only be another edition's; none of them at all is another game or build.
        val required = recipe.data.requiredFiles
        if (required.isNotEmpty() && plan.missing.size == required.size) throw WrongBuildException(
            "This copy of ${game.name} has none of the files ${recipe.name} needs (${required.joinToString()}). Your download was kept.",
        )
        check(plan.files.isNotEmpty()) { "No files matched ${recipe.data.include}. Is the download complete?" }

        if (recipe.data.mode == "saf") {
            val hint = recipe.data.safHint?.let(Uri::parse)
            val tree = keptTree(hint) ?: run {
                s.jobs.update(key) { it.copy(progress = null, message = "Choose 'Use this folder' in the picker…") }
                val request = TreeRequest(initialUri = hint, title = recipe.name, result = CompletableDeferred())
                _treeRequest.value = request
                request.result.await() ?: error("No folder chosen")
            }
            check(hint == null || tree.authority == hint.authority) {
                "That isn't ${recipe.name}'s own folder. Try again, and tap 'Use this folder' right when the picker opens."
            }
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            s.placer.copyToTree(plan, recipe.data, tree) { p, f -> s.jobs.update(key) { it.copy(progress = p, message = f) } }
            return warn(plan.missing) + "Copied ${plan.files.size} files" + afterPlaced(game)
        }

        val directX = directXFiles(game, recipe, key)
        val before = s.files.placedBuild(target)
        record?.let { s.files.markPlacing(target, it) }
        val dest = s.placer.copyToShared(plan, recipe.data, unchangedSince(game, target, record)) { p, f ->
            s.jobs.update(key) { it.copy(progress = p, message = f) }
        }
        directX.forEach { (file, name) -> withContext(Dispatchers.IO) { file.copyTo(java.io.File(dest, name), overwrite = true) } }
        // Saving the record below waits until Android has written the whole copy out, which can take a minute or more.
        s.jobs.update(key) { it.copy(progress = null, message = "Writing the files to storage…") }
        // Switching versions mustn't leave the other one's own files among these.
        if (recipe.steam.versions.isNotEmpty() && recipe.data.rootMarker == null && record != null && before != null) {
            withContext(Dispatchers.IO) { BuildCheck.leftBehind(dest, before.build.files, record.build.files).forEach { it.delete() } }
        }
        record?.let { s.files.markPlacedBuild(target, it) }
        val extras = s.installer.resolveExtras(recipe.apk)
        for (extra in extras) {
            s.jobs.update(key) { it.copy(progress = null, message = "Downloading ${extra.fileName}") }
            s.installer.download(extra, destDir = dest) { p -> s.jobs.update(key) { it.copy(progress = p) } }
        }
        val extraNote = if (extras.isEmpty()) "" else " plus ${extras.joinToString { it.fileName }}"
        return warn(plan.missing) + "Copied ${plan.files.size} files$extraNote to ${dest.path}" + dlc?.problem.orEmpty() + afterPlaced(game)
    }

    /**
     * The recipe's [DirectXFile]s, unpacked from the DirectX package in the game's download, else from Steam's copy of it,
     * and kept for the next Set up.
     */
    private suspend fun directXFiles(game: LibraryGame, recipe: Recipe, key: String): List<Pair<java.io.File, String>> = withContext(Dispatchers.IO) {
        val wanted = recipe.data.directX
        val kept = java.io.File(ctx.filesDir, "directx").apply { mkdirs() }
        fun unpackFrom(dir: java.io.File, files: List<DirectXFile>) {
            val cabs = dir.walkTopDown().filter { it.isFile && it.extension.equals("cab", ignoreCase = true) }.associateBy { it.name.lowercase() }
            for (f in files) {
                val cab = cabs[f.archive.lowercase()] ?: continue
                val part = java.io.File(kept, "${f.file}.part").apply { writeBytes(Cabinet.read(cab, f.file)) }
                check(part.renameTo(java.io.File(kept, f.file))) { "Couldn't save ${f.file}" }
            }
        }
        fun missing() = wanted.filterNot { java.io.File(kept, it.file).isFile }
        if (missing().isNotEmpty()) unpackFrom(s.files.dir(game), missing())
        val missing = missing()
        if (missing.isNotEmpty()) {
            check(s.steam.steamId64() != null) {
                "${recipe.name} needs ${missing.joinToString { it.file }} from Microsoft's DirectX package, which PortHub gets from Steam. " +
                    "Sign in to Steam (any account) and set up again."
            }
            val dir = java.io.File(ctx.cacheDir, "directx")
            try {
                s.steamDownloads.download(
                    DIRECTX_APP, dir, os = "windows", branch = "public", osArch = null, depots = listOf(DIRECTX_DEPOT),
                    files = missing.map { "**${it.archive}" }, onReady = {},
                    onProgress = { p, _ -> s.jobs.update(key) { it.copy(progress = p, message = "Getting Microsoft's DirectX files…") } },
                )
                unpackFrom(dir, missing)
                check(missing().isEmpty()) { "Steam's DirectX package has no ${missing().joinToString { it.archive }}" }
            } finally {
                dir.deleteRecursively()
            }
        }
        wanted.map { java.io.File(kept, it.file) to it.file }
    }

    private class DlcList(val file: java.io.File?, val problem: String)

    /** Writes the recipe's [OwnedDlcSpec] for a Steam copy. The game itself works without it, so no answer from Steam isn't an error. */
    private suspend fun dlcList(game: LibraryGame, recipe: Recipe): DlcList? {
        val spec = recipe.data.ownedDlc ?: return null
        if (game.store != Store.STEAM) return null
        val owned = runCatching { s.steam.confirmedOwned(spec.packs.keys) }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException && !it.isSteamTimeout()) throw it
            android.util.Log.w("PortHub", "couldn't ask Steam which DLC is owned", it)
            return DlcList(null, ". Steam didn't say which DLC you own, so it stays locked: set up again later to add it")
        }
        val text = spec.text(owned) ?: return DlcList(null, "")
        return DlcList(java.io.File(ctx.cacheDir, "owned-dlc.txt").apply { writeText(text) }, "")
    }

    /** The folder [hint] points at, if the player already let PortHub use it: then there's no need to ask again. */
    private fun keptTree(hint: Uri?): Uri? {
        val id = hint?.let { runCatching { DocumentsContract.getDocumentId(it) }.getOrNull() } ?: return null
        return ctx.contentResolver.persistedUriPermissions.firstOrNull {
            it.isWritePermission && it.uri.authority == hint.authority &&
                runCatching { DocumentsContract.getTreeDocumentId(it.uri) }.getOrNull() == id
        }?.uri
    }

    /**
     * The port now has its own copy, so PortHub's download is only needed to set up again: remember that,
     * and delete it at once when the player asked for that (Accounts screen).
     */
    private fun afterPlaced(game: LibraryGame): String {
        s.files.markPlaced(game)
        if (!s.files.deleteAfterSetup) return ""
        s.files.delete(game)
        return ". Deleted PortHub's download to free space"
    }

    private fun warn(missing: List<String>) =
        if (missing.isEmpty()) "" else "Missing ${missing.joinToString()}. "

    // ------------------------------------------------------------------ plumbing

    /** Runs [block] as a tracked job in the app scope (survives leaving the screen). */
    private fun launchJob(key: String, label: String, block: suspend (String) -> String) {
        if (s.jobs.isRunning(key)) return
        s.jobs.set(key, JobState(label, cancellable = true))
        WorkService.start(ctx, label)
        val job = s.appScope.launch {
            try {
                track(key, label, block)
            } catch (_: Throwable) {
                // already recorded on the job by track()
            } finally {
                WorkService.stopIfIdle(ctx)
            }
        }
        s.jobs.attach(key, job)
    }

    /**
     * Stops whatever is running for [recipe]: Set up, or a single download or build. What was downloaded so far
     * stays, so setting up again carries on from there, or the player can delete it to free the space.
     */
    fun cancel(game: LibraryGame, recipe: Recipe) {
        listOf(setupKey(recipe), downloadKey(game), apkKey(recipe), dataKey(recipe)).forEach(s.jobs::cancel)
    }

    /** Runs [block] inline, recording progress/result/error on [key]. Rethrows so chains stop. */
    private suspend fun track(key: String, label: String, block: suspend (String) -> String) {
        if (s.jobs.state.value[key]?.running != true) s.jobs.set(key, JobState(label))
        val started = PerfLog.start()
        try {
            val msg = block(key)
            PerfLog.record(ctx, key, "job", PerfLog.since(started), "label=${label.replace(' ', '_')} result=ok")
            s.jobs.set(key, JobState(label, 1f, msg, running = false))
        } catch (t: Throwable) {
            PerfLog.record(ctx, key, "job", PerfLog.since(started), "label=${label.replace(' ', '_')} result=${if (t is kotlinx.coroutines.CancellationException) "cancelled" else "error"}")
            // Steam timeouts are CancellationExceptions too, but those are retried below this and reach here
            // as other errors; a cancellation that gets this far is the player pressing Cancel.
            val cancelled = t is kotlinx.coroutines.CancellationException
            s.jobs.set(key, JobState(label, null, if (cancelled) CANCELLED else "", running = false,
                error = if (cancelled) null else t.rootMessage()))
            throw t
        }
    }

    companion object {
        const val CANCELLED = "Cancelled"
        // "Steamworks Common Redistributables" and its June 2010 DirectX package.
        private const val DIRECTX_APP = 228980
        private const val DIRECTX_DEPOT = 228990

        /**
         * A best-effort recipe for a catalog port we have no hand-written recipe for:
         * install its APK and stage the full game folder for the port's own importer.
         */
        fun genericRecipe(port: CatalogPort, game: LibraryGame): Recipe? {
            // The catalog's own APK link, or else the latest release of the port's GitHub repo.
            val apk = port.apkUrl?.let { ApkSource(directUrl = it) }
                // "newest": many ports only publish pre-releases, which GitHub's "latest" skips.
                ?: port.githubRepo?.let { ApkSource(repo = it, tag = "newest", assetPattern = port.apkPattern ?: DEFAULT_APK_PATTERN) }
                ?: return null
            val folder = game.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "Game${game.id}" }
            val backup = game.store == Store.BACKUP
            // Switch dumps and disc images (often many GB) are used where they are.
            val inPlace = backup && (game.meta["kind"]?.startsWith("switch") == true || game.meta["kind"] == "dir" ||
                (game.meta["kind"] != "n64" && dev.porthub.store.Systems.isDisc(game.meta["system"])))
            return Recipe(
                id = "catalog-${port.id}",
                catalogId = port.id,
                name = port.title,
                game = game.name,
                steamAppIds = listOfNotNull(game.steamAppId),
                apk = apk,
                data = if (inPlace) DataSpec(mode = "source") else DataSpec(mode = "stage", target = "PortHub/$folder"),
                notes = when {
                    inPlace -> "Installs the port. Your dump stays " +
                        (game.meta["path"]?.let { "at $it" } ?: "where it is") + "; pick it when the port asks."
                    backup -> "Installs the port and copies your dump to Internal storage/PortHub/$folder. Pick it when the port asks."
                    else -> "Downloads the Windows version, installs the port and copies the game to " +
                        "Internal storage/PortHub/$folder. See the port's README for where it wants the files."
                },
            )
        }
    }
}
