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
import dev.porthub.ports.IisuConfig
import dev.porthub.ports.IisuExport
import dev.porthub.ports.Recipe
import dev.porthub.ports.HadesSetup
import dev.porthub.ports.HadesSaves
import dev.porthub.providers.ApkProvider
import dev.porthub.providers.GameBuild
import dev.porthub.providers.Providers
import dev.porthub.providers.SetupHost
import dev.porthub.providers.SetupPart
import dev.porthub.providers.UnityTools
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.steam.rootMessage
import dev.porthub.vault.Listing
import dev.porthub.vault.LocalCheck
import dev.porthub.vault.LocalMatch
import dev.porthub.vault.LocalSource
import dev.porthub.vault.SourceGoneException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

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

    private val questions = kotlinx.coroutines.sync.Mutex()

    /** Asks the player a yes/no. Setups run side by side and there's one dialog, so each question waits for the one before. */
    private suspend fun ask(title: String, text: String, confirm: String, url: String? = null, urlLabel: String? = null): Boolean = questions.withLock {
        val answer = CompletableDeferred<Boolean>()
        _confirmRequest.value = ConfirmRequest(title, text, confirm, url, urlLabel, answer)
        try { answer.await() } finally { _confirmRequest.value = null }
    }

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

    private fun hadesSaves() = HadesSaves(ctx, s.bridge, s.unityBuilder.signingCertificate())

    /** Hades' saves as .sav files, to or from Files -> PortHub Saves. */
    fun transferHades(game: LibraryGame, restore: Boolean) {
        require(game.steamAppId == 1145360)
        launchJob(cloudKey(game), "Hades saves") {
            if (!restore) return@launchJob hadesSaves().export()
            val uri = pickFile() ?: return@launchJob "Import cancelled"
            val answer = ask(
                "Import this Hades save?", "The same slot is replaced. A backup goes to Files → PortHub Saves first. Steam Cloud stays unchanged.", "Import"
            )
            if (!answer) return@launchJob "Cancelled"
            hadesSaves().restore(uri)
        }
    }

    /** Both copies of a game's saves changed: the player picks one, or null to leave both. */
    class SaveChoice(val plan: dev.porthub.saves.SavePlan, val canUpload: Boolean, val store: String, val result: CompletableDeferred<dev.porthub.saves.Side?>)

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

    /** Who's signed in at [game]'s store right now, if its saves can be synced. */
    private fun cloudAccount(game: LibraryGame): String? = when (game.store) {
        Store.STEAM -> s.steam.steamId64()?.toString()
        Store.GOG -> s.gog.userId?.takeIf { s.gog.signedIn.value }
        else -> null
    }

    /** A store's cloud that has nothing for this port. Its saves can still be exported, imported and restored. */
    private class NoCloud(override val store: String, private val why: String) : dev.porthub.saves.CloudTransport {
        override suspend fun list() = throw dev.porthub.gog.NoCloudSaves(why)
        override suspend fun download(file: dev.porthub.steam.SteamCloudSaves.CloudFile, dest: java.io.File) = throw dev.porthub.gog.NoCloudSaves(why)
        override suspend fun upload(files: Map<dev.porthub.steam.SteamCloudSaves.CloudFile, java.io.File>, onProgress: (String) -> Unit) = throw dev.porthub.gog.NoCloudSaves(why)
    }

    /** Scoped to the store's account, the game, the port and its app: none of them may pass for another's last sync. */
    private fun saveSync(
        game: LibraryGame, recipe: Recipe, account: String = cloudAccount(game) ?: throw java.io.IOException("Sign in to ${game.store.label} first"),
        copy: SaveCopy? = null,
    ): dev.porthub.saves.SaveSync {
        val gog = game.store == Store.GOG
        val hades = recipe.hadesAudio != null
        val spec = if (hades) dev.porthub.ports.SaveSpec("", "", upload = true) else requireNotNull(recipe.saves)
        val mapped = if (gog) spec.forGog() else spec
        val scope = "${if (gog) "gog-" else ""}$account-${game.id}-${recipe.id}-${s.installer.knownPackage(recipe)}".replace(Regex("[^A-Za-z0-9._-]"), "_")
        return dev.porthub.saves.SaveSync(
            when {
                mapped == null -> NoCloud(game.store.label, NOT_MAPPED)
                gog -> s.gogSaves.of(game.id)
                else -> s.cloudSaves.of(requireNotNull(game.steamAppId))
            },
            mapped ?: spec,
            root = copy?.dir ?: if (hades) hadesCopy else requireNotNull(s.placer.savesDir(recipe)),
            backups = saveBackups(game, recipe),
            state = java.io.File(ctx.filesDir, "save-sync/$scope.json"),
            staging = java.io.File(ctx.cacheDir, "save-sync/$scope"),
            place = if (hades) HadesSaves::slot else { path -> dev.porthub.steam.SteamCloudSaves.localPath(path, mapped ?: spec) },
            deliver = { names -> if (copy != null) copy.deliver(names) else if (hades) hadesSaves().install(hadesCopy, names) },
            unchanged = { if (copy != null) copy.unchanged() else if (hades) requireSameHades() },
            sendNew = when {
                hades || mapped?.upload != true -> null
                gog -> if (recipe.savesAmongGame) null else ({ _: String -> true })
                mapped.new.isEmpty() -> null
                else -> mapped::mayBeNew
            },
        )
    }

    /** Hades keeps its saves in its own storage, so a sync works on this copy of them. */
    private val hadesCopy get() = java.io.File(ctx.cacheDir, "hades-copy")

    private suspend fun requireSameHades() {
        val again = java.io.File(ctx.cacheDir, "hades-again")
        try {
            hadesSaves().snapshot(again)
            fun java.io.File.content() = listFiles().orEmpty().associate { it.name to dev.porthub.saves.SaveSync.sha1(it) }
            if (again.content() != hadesCopy.content()) throw java.io.IOException(SAVES_MOVED_ON)
        } finally { again.deleteRecursively() }
    }

    /** A copy of the saves that a game's app handed over ([PortBridge.saves]), and the way back. */
    private inner class SaveCopy(val pkg: String, val folder: java.io.File, val dir: java.io.File, val spec: dev.porthub.ports.SaveSpec, all: List<dev.porthub.ports.PortSave>) {
        private fun wanted(all: List<dev.porthub.ports.PortSave>) = all.filter { f -> spec.exclude.none { f.path.startsWith(it.replace('\\', '/'), ignoreCase = true) } }
        val saves = wanted(all)
        private val certificate = s.unityBuilder.signingCertificate()
        /** False: this storage tells upper from lower case, which the save folder doesn't, so files could be missed. */
        suspend fun fill(): Boolean {
            dir.deleteRecursively(); dir.mkdirs()
            val probe = java.io.File(dir, "Case")
            probe.writeText("")
            val same = java.io.File(dir, "cASE").exists()
            probe.delete()
            if (!same) return false
            if (dir.usableSpace < saves.sumOf { it.size } * 2 + (16L shl 20)) throw java.io.IOException("Not enough free space to copy the saves")
            s.bridge.copySaves(pkg, certificate, saves, dir)
            return true
        }
        suspend fun unchanged() { if (s.bridge.saves(pkg, certificate, folder)?.let(::wanted)?.toSet() != saves.toSet()) throw java.io.IOException(SAVES_MOVED_ON) }
        suspend fun deliver(names: List<String>) = s.bridge.putSaves(pkg, certificate, dir, names, saves)
    }

    /** [saveSync] with the saves as they are now. A game's app that can hand them over does, so that it can refuse while it's open. */
    private suspend fun freshSaveSync(game: LibraryGame, recipe: Recipe): dev.porthub.saves.SaveSync {
        if (recipe.hadesAudio != null) hadesSaves().snapshot(hadesCopy)
        val direct = saveSync(game, recipe)
        val pkg = recipe.bridgePackage ?: return direct
        val folder = s.placer.savesDir(recipe) ?: return direct
        // Asked in any case: this is also when the app undoes a change of its own that was cut off.
        val saves = s.bridge.saves(pkg, s.unityBuilder.signingCertificate(), folder) ?: return direct
        // A sync that was cut off is undone in the folder itself, whichever way it went.
        if (direct.read().pending != null) return direct
        val copy = SaveCopy(pkg, folder, java.io.File(ctx.externalCacheDir ?: return direct, "save-copy/${recipe.id}"), requireNotNull(recipe.saves), saves)
        return if (copy.saves.size <= PortBridge.MOST_SAVES && copy.fill()) saveSync(game, recipe, copy = copy) else direct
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
            val writing = recipe.saves != null && cloudAccount(game) != null &&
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

    /** Compares the port's saves with its store's cloud and brings the older side up to date. Only ever started by the player. */
    fun syncSaves(game: LibraryGame, recipe: Recipe, want: dev.porthub.saves.Side? = null) {
        launchJob(cloudKey(game), "Syncing saves") { key ->
            cloudLists.remove(game.key)
            if (game.store == Store.STEAM) s.steam.awaitOnline()
            val r = freshSaveSync(game, recipe).sync(
                want = want,
                choose = { plan ->
                    val answer = CompletableDeferred<dev.porthub.saves.Side?>()
                    _saveChoice.value = SaveChoice(plan, recipe.canUploadSaves(game.store), game.store.label, answer)
                    try { answer.await() } finally { _saveChoice.value = null }
                },
                safe = { requireSavesFree(game, recipe) },
                progress = { m -> s.jobs.update(key) { it.copy(message = m) } },
            ) ?: return@launchJob "Cancelled. Nothing was changed."
            when (r.from) {
                null -> "Saves on this device match ${game.store.label} Cloud"
                dev.porthub.saves.Side.CLOUD -> "Copied ${r.files} save file(s) from ${game.store.label} Cloud"
                dev.porthub.saves.Side.DEVICE -> "Sent ${r.files} save file(s) to ${game.store.label} Cloud"
            } + (r.backup?.let { ". What they replaced is kept under \"${it.name}\"" } ?: "") +
                (if (r.goneFromCloud > 0) ". ${r.goneFromCloud} file(s) on this device are no longer in ${game.store.label} Cloud; they were left alone" else "")
        }
    }

    private val savePrefs = ctx.getSharedPreferences("save_status", Context.MODE_PRIVATE)

    /** The signed-in Steam account. While Steam isn't connected yet, or offline, the one that was signed in last. */
    private fun statusAccount(game: LibraryGame): String? = if (game.store == Store.STEAM) lastSteamAccount()?.toString() else cloudAccount(game)

    private fun lastSteamAccount(): Long? {
        s.steam.steamId64()?.let { if (savePrefs.getLong("account", 0) != it) savePrefs.edit().putLong("account", it).apply(); return it }
        return savePrefs.getLong("account", 0).takeIf { it != 0L && s.steam.hasSavedLogin }
    }

    /** [none]: why the store has no saves to sync with. */
    private class CloudList(val account: String, val at: Long, val files: List<dev.porthub.steam.SteamCloudSaves.CloudFile>?, val none: String? = null)
    private val cloudLists = java.util.concurrent.ConcurrentHashMap<String, CloudList>()
    private val saveStatuses = java.util.concurrent.ConcurrentHashMap<String, dev.porthub.saves.SaveStatus>()

    /** What [saveStatus] last said about [game], to show at once. */
    fun knownSaveStatus(game: LibraryGame): dev.porthub.saves.SaveStatus? = saveStatuses[game.key]

    /**
     * Asks the store which saves [game] has in the cloud, for [saveStatus]. Changes nothing on either side. False when that's
     * known already or can't be asked now.
     */
    suspend fun lookAtCloud(game: LibraryGame): Boolean {
        val account = cloudAccount(game)
        if (account == null || (game.store == Store.STEAM && !s.steam.online) || s.jobs.isRunning(cloudKey(game))) return false
        cloudLists[game.key]?.let { if (it.account == account && System.currentTimeMillis() - it.at < 120_000) return false }
        val cloud = if (game.store == Store.GOG) s.gogSaves.of(game.id) else s.cloudSaves.of(game.steamAppId ?: return false)
        var none: String? = null
        val files = try { cloud.list() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: dev.porthub.gog.NoCloudSaves) { none = e.message; null }
            catch (e: Exception) {
                // GOG has no connection to watch, so it isn't asked again right away.
                if (game.store == Store.GOG) {
                    dev.porthub.diagnostics.Log.w("Actions", "GOG Cloud list failed", e)
                    cloudLists[game.key] = CloudList(account, System.currentTimeMillis(), null)
                }
                return false
            }
        // A sync that began meanwhile may have changed what was just listed.
        if (s.jobs.isRunning(cloudKey(game))) return false
        cloudLists[game.key] = CloudList(account, System.currentTimeMillis(), files, none)
        return true
    }

    /** How the saves of the port in use stand (of [recipes], the one the player chose, or the first installed). Changes nothing. */
    suspend fun saveStatus(game: LibraryGame, recipes: List<Recipe>): dev.porthub.saves.SaveStatus =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { findSaveStatus(game, recipes).also { saveStatuses[game.key] = it } }

    private fun findSaveStatus(game: LibraryGame, recipes: List<Recipe>): dev.porthub.saves.SaveStatus {
        fun of(kind: dev.porthub.saves.SaveStatus.Kind, reason: String = "") = dev.porthub.saves.SaveStatus(kind, reason = reason, store = game.store.label)
        val here = recipes.filter(s::isInstalled)
        val recipe = here.firstOrNull { it.id == s.shelf.port(game.key) } ?: here.firstOrNull()
        return when {
            game.steamAppId == null && game.store != Store.GOG ->
                of(dev.porthub.saves.SaveStatus.Kind.UNSUPPORTED, "Only games from Steam and GOG can sync. The saves stay on this device.")
            (if (recipe == null) recipes.none { it.syncsSaves } else !recipe.syncsSaves) ->
                of(dev.porthub.saves.SaveStatus.Kind.UNSUPPORTED, "PortHub can't reach this port's saves yet. They stay on this device.")
            recipe == null -> of(dev.porthub.saves.SaveStatus.Kind.NOT_SET_UP)
            !s.placer.hasAllFilesAccess() -> of(dev.porthub.saves.SaveStatus.Kind.NO_ACCESS)
            else -> {
                val account = statusAccount(game) ?: return of(dev.porthub.saves.SaveStatus.Kind.SIGNED_OUT)
                try {
                    val sync = saveSync(game, recipe, account)
                    if (recipe.hadesAudio != null) sync.read().syncedAt.let {
                        dev.porthub.saves.SaveStatus(if (it > 0) dev.porthub.saves.SaveStatus.Kind.UNSEEN else dev.porthub.saves.SaveStatus.Kind.NOT_SYNCED, it)
                    } else {
                        val list = cloudLists[game.key]?.takeIf { it.account == account }
                        // Such as "PortHub/Risk of Rain 2", where the game's own files are too.
                        val status = sync.look(list?.files, shared = recipe.savesAmongGame)
                        val none = list?.none ?: NOT_MAPPED.takeIf { game.store == Store.GOG && recipe.saves?.forGog() == null }
                        if (none == null) status else status.copy(reason = "$none You can still export and import them.")
                    }
                } catch (e: java.io.IOException) {
                    of(dev.porthub.saves.SaveStatus.Kind.UNSUPPORTED, e.message ?: "The saves can't be read.")
                }
            }
        }
    }

    fun exportSaves(game: LibraryGame, recipe: Recipe) {
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
        val zip = java.io.File(android.os.Environment.getExternalStorageDirectory(), "PortHub/${gameFolder(game)}/Save exports/$stamp.zip")
        launchJob(cloudKey(game), "Exporting saves") {
            val n = freshSaveSync(game, recipe).export(zip) { requireSavesFree(game, recipe) }
            "Exported $n save file(s) to Internal storage/PortHub/${gameFolder(game)}/Save exports/${zip.name}"
        }
    }

    fun importSaves(game: LibraryGame, recipe: Recipe) {
        launchJob(cloudKey(game), "Importing saves") {
            val uri = pickFile() ?: return@launchJob "Import cancelled"
            val answer = ask(
                "Import these saves?", "Saves with the same name on this device are replaced, and backed up first. ${game.store.label} Cloud stays as it is.",
                "Import"
            )
            if (!answer) return@launchJob "Import cancelled"
            val input = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Can't open that file")
            val kept = input.use { freshSaveSync(game, recipe).import(it) { requireSavesFree(game, recipe) } }
            "Imported the saves" + (kept?.let { ". What they replaced is kept under \"${it.name}\"" } ?: "")
        }
    }

    /** The port's save backups, newest first. */
    fun listSaveBackups(game: LibraryGame, recipe: Recipe): List<java.io.File> =
        saveBackups(game, recipe).listFiles { f -> f.isDirectory }.orEmpty().sortedByDescending { it.name }

    fun restoreSaves(game: LibraryGame, recipe: Recipe, backup: java.io.File) {
        launchJob(cloudKey(game), "Restoring saves") {
            val kept = freshSaveSync(game, recipe).restore(backup) { requireSavesFree(game, recipe) }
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
        WorkService.start(ctx)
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
        WorkService.start(ctx)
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

    fun requestFor(recipe: Recipe, game: LibraryGame): BuildRequest {
        val request = fitted(recipe).buildRequest(game, branchFor(recipe, game))
        return if (ownFolder(recipe, game) == null) request else request.copy(files = LocalCheck.wanted(recipe), local = true)
    }

    /**
     * Looks for the [games] in [source], a folder or zip that isn't any game's yet. A game that's there in a version its port
     * can't use comes along with why. [only]: the port the player chose, whose answer comes back even if it's another game. Only reads.
     */
    suspend fun identify(
        source: LocalSource, games: List<LibraryGame>, only: Recipe? = null, onFound: (Int) -> Unit, onRead: (Int) -> Unit,
    ): List<LocalMatch> = s.vault.list(source, onFound).use { listing ->
        onRead(listing.files.size)
        withContext(Dispatchers.IO) {
            val paths = listing.files.map { it.path }
            games.mapNotNull { game ->
                val builds = HashMap<String, dev.porthub.vault.LocalBuild>()
                val tries = (if (only != null) listOf(only) else LocalCheck.candidates(paths, s.recipes.forGame(game)).sortedByDescending { it.verified }).mapNotNull { recipe ->
                    ensureActive()
                    val request = fitted(recipe).buildRequest(game, "public").copy(files = LocalCheck.wanted(recipe), local = true)
                    fun LocalMatch.whatThereIs() = try {
                        LocalCheck.find(listing.files, recipe, request, game.name, anyway = true, read = listing::read).let { copy(bytes = it.bytes, missing = it.missing, build = it) }
                    } catch (e: java.io.IOException) { this }
                    try {
                        val build = LocalCheck.find(listing.files, recipe, request, game.name, read = listing::read)
                        builds[recipe.id] = build
                        LocalMatch(game, recipe, build.bytes, build.missing, build = build)
                    } catch (e: dev.porthub.builds.OtherGameException) {
                        if (only == null) null else LocalMatch(game, recipe, problem = e.message, otherGame = true).whatThereIs()
                    } catch (e: java.io.IOException) {
                        LocalMatch(game, recipe, problem = e.message ?: "PortHub couldn't read it.").whatThereIs()
                    }
                }
                // Reading the code takes a while for a big file, so only for the port that's offered.
                tries.minByOrNull { it.verdict }?.let { m -> builds[m.recipe.id]?.let { m.copy(tested = LocalCheck.tested(m.recipe, it, listing::open) { ensureActive() }) } ?: m }
            }.sortedWith(compareBy({ it.verdict }, { it.game.name.lowercase() }))
        }
    }

    /**
     * Compares [match]'s files in [source] with the stores' own lists. It reads all of them, so it runs beside the page and holds nothing
     * up. [onRead] hears how much is done, once there's something to compare with. Null: no store's list covers this copy.
     */
    suspend fun compare(source: LocalSource, match: LocalMatch, onRead: (Float) -> Unit): dev.porthub.builds.Comparison? {
        val build = match.build ?: return null
        val owned = s.library.value.filter { !it.isFromFiles && s.recipes.forGame(it).any { r -> r.id == match.recipe.id } }
        val lists = s.originals.of(match.recipe, owned)
        if (lists.isEmpty()) return null
        val total = build.bytes.coerceAtLeast(1)
        var read = 0L
        return s.vault.list(source) {}.use { listing ->
            withContext(Dispatchers.IO) {
                val files = build.files.associateBy { it.path }
                dev.porthub.builds.Originals.compare(
                    files.mapValues { it.value.size }, lists, { listing.open(build.source(files.getValue(it))) },
                    step = { n ->
                        ensureActive()
                        read += n
                        onRead((read.toFloat() / total).coerceAtMost(1f))
                    },
                    log = { dev.porthub.diagnostics.Log.i("PortHub", "${match.recipe.id} compared with $it") },
                )
            }
        }
    }

    /** The player's own folder or zip [recipe] is set up from; null: [game]'s store. */
    fun ownFolder(recipe: Recipe, game: LibraryGame): LocalSource? =
        if (game.store != Store.BACKUP && LocalCheck.supports(recipe)) s.vault.source(game) else null

    // ------------------------------------------------------------------ one-tap

    /**
     * Download → install (if needed) → copy → launch. The journal records where it is, so a setup that's cut off can say so
     * and carry on. Every step is safe to run again: what's already right isn't downloaded, copied or built twice.
     */
    fun setUp(game: LibraryGame, recipe: Recipe, refreshSteam: Boolean = false) = setUp(game, recipe, refreshSteam, again = false)

    private fun setUp(game: LibraryGame, recipe: Recipe, refreshSteam: Boolean, again: Boolean) {
        val key = setupKey(recipe)
        launchJob(key, "Setting up ${recipe.name}") { recorded(game, recipe, refreshSteam, again) { runSetUp(game, recipe, refreshSteam, key) } }
    }

    /** Stops a setup that's waiting or downloading until the player resumes it, also when PortHub is closed. What's downloaded is kept. */
    fun pause(recipe: Recipe) {
        val key = setupKey(recipe)
        if (s.jobs.state.value[key]?.let { it.running && it.pausable } != true) return
        s.journal.pause(recipe.id)
        s.jobs.cancel(key)
    }

    fun pauseAll() = s.jobs.state.value.filterValues { it.running && it.pausable }.keys.forEach { key ->
        s.journal.pause(key.removePrefix("setup:"))
        s.jobs.cancel(key)
    }

    /** Carries on with a paused setup, at the end of the queue. */
    fun resume(game: LibraryGame, recipe: Recipe) = setUp(game, recipe, s.journal[recipe.id]?.refresh == true)

    /** Leaves a paused setup for good. The game page still offers to carry on from what's there. */
    fun drop(recipe: Recipe) { if (s.journal[recipe.id]?.status == SetupStatus.PAUSED) s.journal.stop(recipe.id, null) }

    /**
     * Carries on with what was waiting or downloading when PortHub went away: Android closed it, or the device restarted.
     * The rest needs the player, so it stays under "Needs attention".
     */
    fun carryOn() {
        val cutOff = s.journal.cutOff
        if (cutOff.isEmpty()) return
        launchJob("resume:all", "Carrying on with your downloads") { key ->
            s.jobs.update(key) { it.copy(message = "Reading your library") }
            // PortHub's screen normally does this, and Android may have started PortHub without it.
            s.steam.resume()
            var started = 0
            for (r in cutOff) {
                val game = kotlinx.coroutines.withTimeoutOrNull(LIBRARY_MS) { s.library.first { all -> all.any { it.key == r.game } } }
                    ?.first { it.key == r.game } ?: continue
                val recipe = recipesOf(game).firstOrNull { it.id == r.recipe } ?: continue
                // The player was quicker, or has cancelled it since.
                if (s.journal[r.recipe]?.status != SetupStatus.INTERRUPTED) continue
                setUp(game, recipe, r.refresh, again = true)
                started++
                // In line before the next one starts, or that one could get in first.
                kotlinx.coroutines.withTimeoutOrNull(IN_LINE_MS) {
                    s.jobs.state.first { all -> all[downloadKey(game)]?.let { it.running && (it.idle || it.message.isNotEmpty() || s.journal[r.recipe]?.step == SetupStep.ACQUIRE) } == true || all[setupKey(recipe)]?.running != true }
                }
            }
            if (started == 0) "Nothing left to carry on with" else "Carried on with $started"
        }
    }

    private fun recipesOf(game: LibraryGame): List<Recipe> =
        dev.porthub.ports.Offers.forGame(game, s.recipes, s.catalog.matchesFor(game.name)).let { o -> o.recipes + o.generic.mapNotNull { genericRecipe(it, game) } }

    /** Puts PortHub's newer Hades runner under the installed game, without the Steam download ([HadesSetup.rebuild]). */
    fun updateHadesRunner(game: LibraryGame, recipe: Recipe) {
        val key = setupKey(recipe)
        launchJob(key, "Updating ${recipe.name}") {
            recorded(game, recipe) {
                preflight(recipe, key)
                s.journal.step(recipe.id, SetupStep.BUILD)
                val apk = HadesSetup.rebuild(ctx, recipe, s.embedBuilder) { m -> s.jobs.update(key) { it.copy(message = m) } }
                s.journal.step(recipe.id, SetupStep.INSTALL)
                installHades(apk, key)
                recordDone(recipe)
                "Updated"
            }
        }
    }

    fun canUpdateHadesRunner(): Boolean = HadesSetup.canUpdateRunner(ctx, s.installer, s.unityBuilder.signingCertificate())

    /** Runs [work] as a setup the journal follows. [work] marks it done itself. */
    private suspend fun recorded(game: LibraryGame, recipe: Recipe, refresh: Boolean = false, again: Boolean = false, work: suspend () -> String): String {
        val journal = s.journal
        journal.begin(recipe.id, game.key, game.name, refresh, again)
        try {
            return work()
        } catch (t: Throwable) {
            // The game itself opening can't fail a setup that's done.
            if (journal[recipe.id]?.status !in listOf(SetupStatus.DONE, SetupStatus.PAUSED)) {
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
            val provider = Providers.of(recipe)
            // First, while the player is still here to answer: the rest may run hours later.
            preflight(recipe, key)
            if (recipe.hadesAudio != null) {
                check(game.steamAppId == 1145360)
                (recipe.unavailable ?: HadesSetup.incompatibility(ctx))?.let { error(it) }
            }
            return s.work.alone(game.key, { queue(recipe, key, "Waiting for the other setup of ${game.name}") }) { setUpFiles(game, recipe, refreshSteam, key, provider, journal) }
    }

    private suspend fun setUpFiles(
        game: LibraryGame, recipe: Recipe, refreshSteam: Boolean, key: String, provider: dev.porthub.providers.PortProvider, journal: dev.porthub.setup.SetupJournal,
    ): String {
            unqueue(recipe, key)
            val prepared = setupRecipe(recipe, key)
            val ready = provider.ready(Host(game, prepared, key), refreshSteam)
            if (prepared.needsGameFiles && !ready) {
                val own = ownFolder(prepared, game)
                val step1 = when {
                    own != null -> "Checking your files"
                    game.store == Store.BACKUP -> "Importing your backup"
                    else -> "Downloading from ${game.store.label}"
                }
                val message = provider.downloading ?: step1
                s.jobs.update(key) { it.copy(message = message) }
                track(downloadKey(game), if (own != null) "Copying your files" else "Downloading ${game.name}") { acquire(game, prepared, it, key) }
            }
            journal.update(recipe.id) { it.copy(build = s.files.record(game)?.fingerprint) }
            // The copy of the player's own folder is only there for this setup, so its files can be moved on: no second copy.
            val moves = ownFolder(prepared, game) != null && provider == ApkProvider && prepared.data.mode in listOf("shared", "stage")
            val used = if (moves) prepared.copy(data = prepared.data.copy(move = true)) else prepared
            val host = Host(game, used, key)
            s.work.builds.take({ s.jobs.update(key) { it.copy(message = "Waiting for another game's setup to finish") } }) {
                provider.prepare(host)
                host.installCompanions()
            }
            // Games played inside a shared runner get an app of their own, so they show on the home screen.
            // Declining Android's install dialog only skips that; the game page offers it again.
            if (recipe.launch != null && !hasHomeApp(recipe)) {
                s.jobs.update(key) { it.copy(message = "Adding ${game.name} to the home screen") }
                runCatching { track(homeKey(recipe), "Adding ${game.name} to the home screen") { doHomeApp(game, recipe, it) } }
            }
            // Opening the game would take the memory the other setups need, and nobody may be looking.
            if (s.jobs.state.value.any { (k, j) -> k != key && j.running && k.startsWith("setup:") }) {
                journal.step(recipe.id, SetupStep.LAUNCH)
                recordDone(recipe)
                return "Ready" + provider.nextStep(recipe, game)
            }
            if (provider.mustOpen) {
                s.jobs.update(key) { it.copy(message = if (foreground.value) "Opening ${game.name}" else "Return to PortHub to open ${game.name}") }
                foreground.first { it }
            }
            journal.step(recipe.id, SetupStep.LAUNCH)
            // Before opening it: a big game can push PortHub out of memory, which isn't a failed setup.
            recordDone(recipe)
            val launched = launchPort(recipe, game)
            if (provider.mustOpen) check(launched) { "${game.name} is installed, but it couldn't be opened" }
            return "Ready" + provider.nextStep(recipe, game)
    }

    /** The shared folder [recipe]'s game files go to, as [GameFiles] knows it. */
    private fun sharedTarget(game: LibraryGame, recipe: Recipe): String? =
        Providers.of(recipe).sharedFolder(recipe, folderName(game))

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
     * graphics driver, and mods off. The settings stay as they are, and so do the game's files and saves. Says in an exception why it can't.
     */
    suspend fun startSafe(recipe: Recipe, game: LibraryGame) {
        val pkg = recipe.bridgePackage
        if (pkg != null) {
            val status = portStatus(recipe)
            check(status?.running != true) { "The game is open. Quit it first." }
            check(canStartSafe(recipe, status) && s.bridge.startSafe(pkg, s.unityBuilder.signingCertificate())) { "The game's app didn't answer. Set it up again to use safe mode." }
        }
        // Mods a loader reads stay off until the player turns them back on, in the game's Settings: PortHub can't tell when this start is over.
        if (modInstaller(recipe) == null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { mods(game, recipe)?.allOff() }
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
        val globalJson = global.toJson()
        val isCustom = globalTouch.custom(pkg)
        when (GlobalTouchSync.decide(localJson, globalTouch.lastSynced(pkg), globalJson, dev.porthub.touch.TouchSettings.standard().toJson(), isCustom)) {
            GlobalTouchSync.Action.NONE -> {
                globalTouch.markSynced(pkg, localJson)
                if (isCustom && localJson == globalJson) globalTouch.setCustom(pkg, false)
            }
            GlobalTouchSync.Action.KEEP_LOCAL -> {
                globalTouch.setCustom(pkg, true)
                globalTouch.markSynced(pkg, localJson)
            }
            GlobalTouchSync.Action.PUSH_GLOBAL ->
                if (s.bridge.touch(pkg, cert, global) != null) {
                    globalTouch.setCustom(pkg, false)
                    globalTouch.markSynced(pkg, globalJson)
                }
        }
        return globalTouch.load()
    }

    /** Whether [recipe]'s app keeps a layout of its own instead of following the global one. */
    fun gameTouchCustom(recipe: Recipe): Boolean = recipe.bridgePackage?.let(globalTouch::custom) == true

    /** The layout currently kept inside [recipe]'s app. */
    suspend fun gameTouchSettings(recipe: Recipe): dev.porthub.touch.TouchSettings? =
        recipe.bridgePackage?.takeIf { recipe.touch }?.let { s.bridge.touch(it, s.unityBuilder.signingCertificate()) }

    /** Saves a per-game layout in [recipe]'s app. A layout equal to the global one stops being a custom layout. */
    suspend fun saveGameTouch(recipe: Recipe, settings: dev.porthub.touch.TouchSettings): String? {
        val pkg = recipe.bridgePackage?.takeIf { recipe.touch } ?: return null
        val cert = s.unityBuilder.signingCertificate() ?: return "The game's app didn't answer."
        val saved = s.bridge.touch(pkg, cert, settings) ?: return "The game's app didn't take the changes."
        val json = saved.toJson()
        val custom = json != globalTouchSettings().toJson()
        globalTouch.setCustom(pkg, custom)
        globalTouch.markSynced(pkg, json)
        return null
    }

    /** Makes [recipe]'s app follow the global layout again. */
    suspend fun useGlobalTouch(recipe: Recipe): Boolean {
        val pkg = recipe.bridgePackage?.takeIf { recipe.touch } ?: return false
        val cert = s.unityBuilder.signingCertificate() ?: return false
        val global = globalTouchSettings()
        val json = global.toJson()
        if (s.bridge.touch(pkg, cert, global) == null) return false
        globalTouch.setCustom(pkg, false)
        globalTouch.markSynced(pkg, json)
        return true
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

    private val askingSteam = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Asks Steam whether the signed-in account has [app] and tells [recipe]'s app. When Steam can't be reached, the app goes by the last
     * answer, for a while. Signed out counts as no.
     */
    private suspend fun passOnSteam(recipe: Recipe, app: Int) {
        val owned = if (!s.steam.online && !s.steam.hasSavedLogin) false
        else kotlinx.coroutines.withTimeoutOrNull(STEAM_ANSWER_MS) { runCatching { app in s.steam.confirmedOwned(listOf(app)) }.getOrNull() }
        if (owned != null) s.bridge.steam(requireNotNull(recipe.bridgePackage), s.unityBuilder.signingCertificate(), app, owned)
        dev.porthub.diagnostics.Log.i("Actions", "${recipe.id}: Steam " + when (owned) { true -> "confirmed the game"; false -> "didn't confirm the game"; null -> "didn't answer" })
    }

    /**
     * Starts the port; [game], when known, is remembered as played for the library's Continue row and sorting. A game that needs Steam
     * starts a moment later, once Steam has answered. A touch game first brings its layout and the global one together (briefly, and
     * never blocking on a provider that doesn't answer), so the layout waiting in its app is the player's current one.
     */
    fun launchPort(recipe: Recipe, game: LibraryGame? = null, safe: Boolean = false): Boolean {
        val app = recipe.steamCheck
        if (app != null && game?.store != Store.GOG && game?.store != Store.EPIC) {
            if (s.installer.knownPackage(recipe) == null) return false
            if (!askingSteam.compareAndSet(false, true)) return true
            s.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                try {
                    android.widget.Toast.makeText(ctx, "Asking Steam about ${recipe.game ?: recipe.name}", android.widget.Toast.LENGTH_SHORT).show()
                    passOnSteam(recipe, app)
                    launchPrepared(recipe, game, safe)
                } finally {
                    askingSteam.set(false)
                }
            }
            return true
        }
        return launchPrepared(recipe, game, safe)
    }

    private fun launchPrepared(recipe: Recipe, game: LibraryGame?, safe: Boolean): Boolean {
        if (safe || !recipe.touch || recipe.bridgePackage == null) return openPort(recipe, game, safe)
        if (s.installer.knownPackage(recipe) == null) return false
        pendingTouchRecipe = recipe
        s.appScope.launch {
            runCatching { withTimeoutOrNull(4_000) { syncTouchFor(recipe) } }
            withContext(Dispatchers.Main) { openPort(recipe, game, safe) }
        }
        return true
    }

    private fun openPort(recipe: Recipe, game: LibraryGame? = null, safe: Boolean = false): Boolean {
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
        l.padKeys?.let { put("porthub_pad_keys", it.toString()) }
        // The port's save folder, and the SteamID64 for games that keep saves under it (as Steam Cloud does).
        s.placer.savesDir(recipe)?.let { put("porthub_saves_path", it.path) }
        runCatching { s.steam.client.steamID?.convertToUInt64() }.getOrNull()?.takeIf { it != 0L }
            ?.let { put("porthub_steam_id", it.toString()) }
    }

    /** A runner's boolean extras (Butterscotch reads "porthub_pad_mouse" with getBooleanExtra). */
    private fun launchFlags(l: LaunchSpec): Map<String, Boolean> = buildMap {
        if (l.padMouse) put("porthub_pad_mouse", true)
        if (l.display) put("porthub_display", true)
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

    /** Installed PortHub games with a Steam app id, for `.steam` shortcuts in iiSU's Steam system. */
    private fun iisuSteamGames(): List<Pair<String, Int>> {
        val out = LinkedHashMap<Int, String>()
        for (app in esdeApps().first) {
            val recipe = s.recipes.all.firstOrNull { it.id == app.recipeId } ?: continue
            val id = recipe.steamAppIds.firstOrNull() ?: continue
            out.putIfAbsent(id, app.title)
        }
        return out.map { it.value to it.key }
    }

    /**
     * Exports one `.steam` file (the Steam app id) per installed PortHub game, for iiSU's Steam system.
     * Point iiSU's Steam folder at the chosen folder and pick PortHub as the game's emulator.
     */
    suspend fun exportIisuSteam(): String {
        val shortcut = IisuExport.steamShortcuts(withContext(Dispatchers.IO) { iisuSteamGames() })
        check(shortcut.isNotEmpty()) { "No installed PortHub game with a Steam app id yet." }
        val tree = pickFolder("Choose iiSU's Steam folder") ?: return "Export cancelled"
        runCatching { ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        val count = withContext(Dispatchers.IO) { IisuExport.writeSteam(ctx.contentResolver, tree, shortcut) }
        return "Exported $count .steam shortcut${if (count == 1) "" else "s"} for iiSU. Point iiSU's Steam system at that folder and choose PortHub as its emulator."
    }

    /**
     * Adds PortHub to iiSU's `emuladores.json` (Steam and Windows consoles) and `supported_emulators.json`.
     * Originals are backed up in PortHub's storage; copies of the updated files go to Download/PortHub-iiSU.
     */
    suspend fun configureIisu(): String {
        if (!s.placer.hasAllFilesAccess()) throw java.io.IOException("PortHub needs All files access to update iiSU's emulator files.")
        return withContext(Dispatchers.IO) {
            val dir = java.io.File(android.os.Environment.getExternalStorageDirectory(), "Android/media/com.iisulauncher/iiSULauncher/Emuladores")
            val emFile = java.io.File(dir, "emuladores.json")
            val supFile = java.io.File(dir, "supported_emulators.json")
            check(emFile.isFile && supFile.isFile) { "iiSU's emulator files weren't found. Open iiSU once, then try again." }
            val emText = emFile.readText()
            val supText = supFile.readText()
            val emNew = IisuConfig.addEmulator(emText)
            val supNew = IisuConfig.addSupported(supText)
            val backup = java.io.File(ctx.getExternalFilesDir(null), "iisu-backup").apply { mkdirs() }
            for ((name, old) in listOf("emuladores.json" to emText, "supported_emulators.json" to supText)) {
                val file = java.io.File(backup, name)
                if (!file.exists()) file.writeText(old)
            }
            emFile.writeText(emNew)
            supFile.writeText(supNew)
            val export = java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download/PortHub-iiSU").apply { mkdirs() }
            java.io.File(export, "emuladores.json").writeText(emNew)
            java.io.File(export, "supported_emulators.json").writeText(supNew)
            "PortHub added to iiSU's emulator lists. Copies are in Download/PortHub-iiSU for iiSU's Update emuladores.json."
        }
    }

    /**
     * Copies the installed games' icons into iiSU's Android-apps media folder. iiSU is an Android launcher, so its
     * Apps tab already lists our installed games; these icons decorate them there.
     */
    suspend fun exportIisu(): String {
        val apps = withContext(Dispatchers.IO) { esdeApps().first }
        check(apps.isNotEmpty()) { "No PortHub games are installed yet." }
        if (!s.placer.hasAllFilesAccess()) throw java.io.IOException("PortHub needs All files access to write into iiSU's media folder.")
        val base = java.io.File(android.os.Environment.getExternalStorageDirectory(),
            "Android/media/com.iisulauncher/iiSULauncher/assets/media/android/apps")
        val count = withContext(Dispatchers.IO) {
            var done = 0
            for (app in apps) {
                val pkg = app.packageName
                val icon = runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull() ?: continue
                val bitmap = android.graphics.Bitmap.createBitmap(256, 256, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                icon.setBounds(0, 0, canvas.width, canvas.height)
                icon.draw(canvas)
                val dir = java.io.File(base, pkg).apply { mkdirs() }
                val ok = runCatching {
                    java.io.FileOutputStream(java.io.File(dir, "icon.png")).use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }.getOrDefault(false)
                if (ok) done++
            }
            done
        }
        check(count > 0) { "Couldn't write icons into iiSU's media folder." }
        return "Exported $count icon${if (count == 1) "" else "s"} for iiSU. Its Apps tab already lists installed games; the icons show there."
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
            installSaying(apk, key)
            s.gameSettings.markApplied(recipe, dev.porthub.ports.GameSettings.HOME)
        } finally {
            apk.delete()
        }
        return "${game.name} is on the home screen"
    }

    // -------------------------------------------------- the game's settings page

    /**
     * Gives a Unity or Godot game's app the settings it keeps itself, so they also count when it's started from the home screen.
     * Returns the ones it follows; null when its app is from before PortHub could do this, and needs Set up again.
     */
    suspend fun sendSettings(recipe: Recipe): Set<String>? {
        val values = s.gameSettings.runner(recipe) ?: return emptySet()
        return s.bridge.configure(requireNotNull(recipe.bridgePackage), s.unityBuilder.signingCertificate(), values)
    }

    fun cacheKey(recipe: Recipe) = "cache:${recipe.id}"
    fun reportKey(recipe: Recipe) = "report:${recipe.id}"

    /** The game's mods, for games whose mod loader reads a folder PortHub can reach; null for the others. */
    fun mods(game: LibraryGame, recipe: Recipe): dev.porthub.ports.ModFolder? {
        val dir = recipe.mods?.let { java.io.File(s.placer.sharedRoot(), it.dir) }
            ?: recipe.unity?.takeIf { it.mods.isNotEmpty() }?.let { java.io.File(s.unityBuilder.savesDir(folderName(game)), "Mods") }
        return dir?.let { dev.porthub.ports.ModFolder(it) }
    }

    val configFiles = dev.porthub.ports.ConfigFiles(java.io.File(ctx.filesDir, "config-originals"))

    private fun roots() = s.placer.cards() + s.placer.sharedRoot()

    /** The game's own config files that PortHub can reach, on any storage. */
    fun configs(game: LibraryGame, recipe: Recipe): List<dev.porthub.ports.ConfigFile> {
        if (!s.placer.hasAllFilesAccess()) return emptyList()
        val target = recipe.data.target?.takeIf { recipe.data.mode in listOf("shared", "stage") && !it.startsWith("Android/") }
        val folders = roots().mapNotNull { root -> target?.let { java.io.File(root, it) } } +
            listOfNotNull(s.placer.savesDir(recipe), recipe.unity?.let { s.unityBuilder.savesDir(folderName(game)) }, recipe.godot?.let { s.godotBuilder.savesDir(it) })
        val named = recipe.config?.let { c -> c.files + c.options.map { it.file } }.orEmpty().flatMap { f -> roots().map { java.io.File(it, f) } }
        return configFiles.find(folders.filter { it.isDirectory }, named)
    }

    /** [option]'s file among [found]. */
    fun configOf(option: dev.porthub.ports.ConfigOption, found: List<dev.porthub.ports.ConfigFile>): dev.porthub.ports.ConfigFile? =
        found.filter { f -> f.has(option) && roots().any { java.io.File(it, option.file) == f.file } }.maxByOrNull { it.file.lastModified() }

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

    private val _reportDraft = MutableStateFlow<dev.porthub.diagnostics.ReportDraft?>(null)
    /** A report waiting for the player to go through it. */
    val reportDraft: StateFlow<dev.porthub.diagnostics.ReportDraft?> = _reportDraft
    private val _openReport = MutableStateFlow<dev.porthub.diagnostics.KeptReport?>(null)
    /** One made earlier, opened again. */
    val openReport: StateFlow<dev.porthub.diagnostics.KeptReport?> = _openReport

    fun openReport(r: dev.porthub.diagnostics.KeptReport) { _openReport.value = r }
    fun closeReport() { _reportDraft.value = null; _openReport.value = null }

    private fun part(id: String, title: String, text: String?, required: Boolean = false) =
        dev.porthub.diagnostics.ReportPart(id, title, dev.porthub.diagnostics.ReportCleaner.clean(text.orEmpty()), required)

    /** What sending needs to know about this device. */
    private fun facts(port: String, release: String): dev.porthub.diagnostics.SendFacts {
        val device = s.device.profile.value
        return dev.porthub.diagnostics.SendFacts(port, release, BuildConfig.VERSION_NAME, device.model, dev.porthub.device.CompatibilityResolver.androidName(device.sdk),
            device.soc, device.gpu, abi = if (android.os.Process.is64Bit()) android.os.Build.SUPPORTED_64_BIT_ABIS.first() else android.os.Build.SUPPORTED_32_BIT_ABIS.first())
    }

    /** A report about PortHub itself. [crash]: why it closed, when that's what the report is about. */
    fun reviewAppReport(crash: String? = null) {
        s.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val (why, before) = crash?.let(dev.porthub.diagnostics.CrashText::split) ?: (null to null)
            _reportDraft.value = dev.porthub.diagnostics.ReportDraft("PortHub", listOf(
                part("about", "About", "PortHub ${BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}", required = true),
                part("crash", "Crash", why, required = true),
                part("device", "Device", s.device.report()),
                part("log", "PortHub's log", if (crash == null) dev.porthub.diagnostics.Log.tail(400, 60_000) else before),
            ), facts = facts("porthub", "PortHub ${BuildConfig.VERSION_NAME}").copy(crash = why?.let(dev.porthub.diagnostics.CrashText::trouble)))
        }
    }

    /** Gathers what's useful in a report about [game], for the player to go through: the port, the device, its settings and its last log. */
    fun reviewReport(game: LibraryGame, recipe: Recipe) = launchJob(reportKey(recipe), "Making a report") {
        val status = portStatus(recipe)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val pkg = s.installer.knownPackage(recipe)
            val version = pkg?.let { runCatching { ctx.packageManager.getPackageInfo(it, 0).versionName }.getOrNull() }
            val record = s.journal.records.value[recipe.id]
            val dir = java.io.File(s.placer.sharedRoot(), "PortHub/${folderName(game)}")
            val runs = if (status?.diagnostics == true && pkg != null) s.bridge.diagnostics(pkg, s.unityBuilder.signingCertificate()) else null
            // The run that crashed may not be the last one: players open the game again to see if it works.
            val before = runs?.crashed == 1
            val names = if (before) listOf("previous-run.log", "Logs/game.prev.log") else listOf("last-run.log", "Logs/game.log")
            val log = names.map { java.io.File(dir, it) }.firstOrNull { it.isFile && it.canRead() }
                ?: if (recipe.hadesAudio != null && pkg != null) hadesSaves().log() else null
            val about = listOfNotNull(
                "PortHub ${BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}",
                "Game: ${game.name} (${game.store.label})", "Port: ${recipe.name} [${recipe.id}]",
                "App: ${if (version == null) "not installed" else "$pkg $version" + (s.installer.runsAs(pkg!!)?.let { ", $it" } ?: "")}",
                dev.porthub.device.RuntimeResolver.engine(recipe)?.let { "Runs on: $it" },
                status?.failedAt?.let { "The last start ended in a crash" },
                if (usesUnchecked(game, recipe)) "Files: the player's own, used although they didn't pass the check" else null,
                record?.let { "Last setup: ${it.step} ${it.status}" + (it.error?.let { e -> " ($e)" } ?: "") },
            )
            val state = listOfNotNull(
                status?.let { "Open: ${it.running ?: "not known"}, storage access: ${it.storage ?: "not known"}, has run: ${it.ran ?: "not known"}" },
                status?.takeIf { it.drivers }?.let { st ->
                    "Graphics driver: " + (st.driver?.let { id -> s.drivers.find(id)?.let { "${it.name} (${it.version})" } ?: id.take(12) } ?: "Android's own") +
                        (st.driverUsed?.let { ", last start used $it" } ?: "") +
                        (st.driverError?.let { ", driver error: $it" } ?: "") + if (st.driverFailed) ", crashed while starting" else ""
                },
                s.gameSettings.values(recipe).takeIf { it.isNotEmpty() }?.let { v -> "Settings: " + v.entries.joinToString { "${it.key}=${it.value}" } },
                (s.jobs.state.value[setupKey(recipe)]?.takeIf { it.running })?.let { "Now: " + (setupPart(game, recipe, s.jobs.state.value)?.message?.ifBlank { null } ?: it.message) },
                "May install apps: ${if (s.installer.canInstall()) "yes" else "no"}" +
                    s.dialogs.requests.value.joinToString("") { ". Waiting for: ${it.title} (opened ${it.opened} times, ${if (it.seen) "shown" else "not seen"})" },
            )
            _reportDraft.value = dev.porthub.diagnostics.ReportDraft(game.name, listOf(
                part("about", "About", about.joinToString("\n"), required = true),
                part("runs", "How the game closed", runs?.text()?.ifBlank { null }),
                part("device", "Device", s.device.report()),
                part("state", "Settings and state", state.joinToString("\n")),
                part("log", "PortHub's log for this game", dev.porthub.diagnostics.Log.tail { e -> e.work?.substringAfter(':') in setOf(recipe.id, game.key) }),
                part("game", if (before) "The game's log from the run that crashed" else "The game's last log", log?.let { dev.porthub.ports.logTail(it) }),
            ), facts = facts(recipe.id, playRelease(recipe) ?: "not installed").let { f ->
                val failed = record?.takeIf { it.error != null && it.status != dev.porthub.setup.SetupStatus.DONE }
                f.copy(
                    driver = driverName(status), engine = dev.porthub.device.RuntimeResolver.engine(recipe), step = failed?.step?.name, setup = failed?.error, crash = runs?.trouble(),
                    abi = if (pkg != null && s.installer.runsAs(pkg) == "32-bit") android.os.Build.SUPPORTED_32_BIT_ABIS.firstOrNull() ?: f.abi else f.abi,
                )
            })
            ""
        }
    }

    private fun driverName(status: dev.porthub.ports.PortStatus?) =
        status?.takeIf { it.drivers }?.let { st -> st.driver?.let { s.drivers.find(it)?.name ?: "Another driver" } ?: "Android's own" }

    /** The version of [recipe]'s port that's installed. A game PortHub built goes by PortHub's own. Null: not installed. */
    fun playRelease(recipe: Recipe): String? {
        val pkg = s.installer.knownPackage(recipe) ?: return null
        val version = runCatching { ctx.packageManager.getPackageInfo(pkg, 0).versionName }.getOrNull() ?: return null
        return if (recipe.bridgePackage != null) "PortHub ${BuildConfig.VERSION_NAME}" else dev.porthub.diagnostics.PlayReport.release(version)
    }

    /** Puts together what the player says about how [recipe] runs, for them to look at. It also stays on this device. */
    fun reviewPlay(
        game: LibraryGame, recipe: Recipe, result: dev.porthub.diagnostics.PlayResult, smooth: dev.porthub.diagnostics.Smoothness?, problems: List<dev.porthub.diagnostics.PlayProblem>,
    ) = launchJob(reportKey(recipe), "Making a report") {
        val driver = driverName(portStatus(recipe))
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val device = s.device.profile.value
            val report = dev.porthub.diagnostics.PlayReport(
                java.util.UUID.randomUUID().toString(), game.name, game.store.label, recipe.id, recipe.name, playRelease(recipe) ?: "not known", result, smooth, problems,
                device.model, device.soc, device.gpu, dev.porthub.device.CompatibilityResolver.androidName(device.sdk), driver,
                java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
            )
            s.ownPlayReports.put(report)
            val settings = s.gameSettings.values(recipe).entries.joinToString("\n") { "${it.key}=${it.value}" }
            _reportDraft.value = dev.porthub.diagnostics.ReportDraft(game.name, listOf(
                dev.porthub.diagnostics.ReportPart("play", "What you said, and the device", report.text(), required = true),
                dev.porthub.diagnostics.ReportPart("settings", "The game's settings in PortHub", settings),
            ), play = true, facts = facts(recipe.id, report.release).copy(driver = driver, play = report))
            ""
        }
    }

    /** Saves a report the player went through where other apps can find it. */
    fun saveReport(about: String, text: String): String {
        if (!s.placer.hasAllFilesAccess()) throw java.io.IOException("PortHub needs All files access to save it. Share or copy it instead.")
        val folder = "PortHub/Reports"
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
        val name = "${about.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().take(60).ifEmpty { "Game" }} $stamp.txt"
        val dir = java.io.File(s.placer.sharedRoot(), folder)
        dir.mkdirs()
        java.io.File(dir, name).writeText(text)
        return "Saved as Internal storage/$folder/$name"
    }

    /** A copy other apps can read when the player shares it with them. */
    fun shareableReport(text: String): Uri {
        val dir = java.io.File(ctx.cacheDir, "shared-reports")
        // Not deleted at once: an app may read it a while after the share.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.deleteRecursively() }
        val f = java.io.File(dir, "${java.util.UUID.randomUUID()}/PortHub report.txt")
        f.parentFile!!.mkdirs()
        f.writeText(text)
        return androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".reports", f)
    }

    // ------------------------------------------------------------- single steps

    fun downloadGame(game: LibraryGame, recipe: Recipe) =
        launchJob(downloadKey(game), "Downloading ${game.name}") { key -> preflight(recipe, key); s.work.alone(game.key, {}) { acquire(game, recipe, key) } }

    /** The game page's Build button, for games whose app PortHub makes from files that stay on the device. */
    /** One of PortHub's own runners has all the game's files, so its app can be built again without the download they were moved out of. */
    fun inPlace(recipe: Recipe): Boolean = when {
        recipe.macos != null -> s.macBuilder.isPlaced(recipe)
        recipe.godot != null -> s.godotBuilder.isPlaced(recipe)
        recipe.keepDriving != null -> s.keepDrivingBuilder.isPlaced(recipe)
        recipe.itb != null -> s.itbBuilder.isPlaced(recipe)
        else -> false
    }

    fun buildApp(game: LibraryGame, recipe: Recipe) =
        launchJob(apkKey(recipe), "Building ${game.name}") { key ->
            recorded(game, recipe) {
                preflight(recipe, key)
                s.work.alone(game.key, { s.jobs.update(key) { it.copy(message = "Waiting for the other setup of ${game.name}") } }) {
                    s.work.builds.take({ s.jobs.update(key) { it.copy(message = "Waiting for another game's setup to finish") } }) {
                        Providers.of(recipe).buildAgain(Host(game, recipe, key))
                    }
                }.also { recordDone(recipe) }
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
            val accepted = ask(
                title = "${recipe.name} has no public source",
                text = "Its author shares the app but not its code, so PortHub can't check what's in it. " +
                    "It comes from the author's page, github.com/${recipe.apk.repo}. Install it only if you trust them.",
                confirm = "Install anyway"
            )
            check(accepted) { "Not set up: ${recipe.name} has no public source" }
            s.device.acceptNoSource(recipe)
        }
        if (installed || fit.advice.isEmpty() || !s.device.warnings || s.device.wasWarned(recipe, fit)) return
        s.jobs.update(key) { it.copy(progress = null, message = "Waiting for your answer…") }
        val answer = ask(
            title = "${recipe.name} may not work here",
            text = fit.advice.joinToString("\n\n") + "\n\nYou can still set it up and try.",
            confirm = "Set up anyway"
        )
        check(answer) { "Not set up: it may not work on this device" }
        s.device.markWarned(recipe, fit)
    }

    /** Shows a setup as waiting for its turn. */
    private fun queue(recipe: Recipe, key: String, message: String) {
        s.journal.queued(recipe.id, true)
        s.jobs.update(key) { it.copy(message = message, pausable = true, idle = true) }
    }

    private fun unqueue(recipe: Recipe, key: String) {
        if (s.journal[recipe.id]?.status == SetupStatus.QUEUED) s.journal.queued(recipe.id, false)
        s.jobs.update(key) { it.copy(pausable = false, idle = false) }
    }

    /**
     * Gets the game's files when it's their turn. A store's download only runs while the network and battery allow it, and
     * carries on by itself after that. [setup]: the setup's own job, when it's part of one.
     */
    private suspend fun acquire(game: LibraryGame, recipe: Recipe, key: String, setup: String? = null): String {
        val store = game.store != Store.BACKUP && ownFolder(recipe, game) == null
        val turns = if (store) s.work.downloads else s.work.builds
        fun pausable(on: Boolean) { if (setup != null) s.jobs.update(setup) { it.copy(pausable = on) } }
        var fits = false
        try {
            while (true) {
                try {
                    return turns.take({ ahead ->
                        if (setup != null) queue(recipe, setup, "In the queue")
                        s.jobs.update(key) { it.copy(progress = null, idle = true, message = if (ahead == 0) "Next in the queue" else "In the queue, $ahead ahead of it") }
                    }, since = s.journal[recipe.id]?.takeIf { setup != null }?.askedAt ?: System.currentTimeMillis()) {
                        if (setup != null) { unqueue(recipe, setup); s.journal.step(recipe.id, SetupStep.ACQUIRE) }
                        s.jobs.update(key) { it.copy(idle = false, message = "") }
                        if (!store) return@take doDownload(game, recipe, key, fits)
                        pausable(true)
                        dev.porthub.work.whileAllowed(s.work.hold, onHold = { why ->
                            s.jobs.update(key) { it.copy(progress = null, idle = true, message = why.message) }
                        }) {
                            s.jobs.update(key) { it.copy(idle = false) }
                            doDownload(game, recipe, key, fits)
                        }
                    }
                } catch (e: dev.porthub.work.TightSpace) {
                    // Asked outside the turn, so a question nobody answers doesn't hold up the other downloads.
                    pausable(false)
                    if (!askPlayer(key, "${game.name} may not fit", "${e.message} Setup would stop part-way unless you free up some space.", "Download anyway")) throw e
                    fits = true
                }
            }
        } finally {
            pausable(false)
        }
    }

    /**
     * About how much internal storage putting the download in place takes, and where; null when it takes none. An installed
     * game is replaced, so it already has most of its space.
     */
    private fun laterSpace(game: LibraryGame, recipe: Recipe): Pair<Long, java.io.File>? {
        val provider = Providers.of(recipe)
        if (s.isInstalled(recipe) || recipe.data.move) return null
        if (provider == ApkProvider && recipe.data.mode !in listOf("shared", "stage", "saf")) return null
        val shared = android.os.Environment.getExternalStorageDirectory()
        val there = sharedTarget(game, recipe)?.let { java.io.File(shared, it) }?.takeIf { it.isDirectory }
            ?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        return there to shared
    }

    /** [fits]: the player said to go on although putting the game in place may not fit. */
    private suspend fun doDownload(game: LibraryGame, recipe: Recipe, key: String, fits: Boolean): String = withContext(Dispatchers.IO) {
        try { download(game, recipe, key, fits) } finally { s.work.space.release(key) }
    }

    private suspend fun download(game: LibraryGame, recipe: Recipe, key: String, fits: Boolean): String {
        val dir = s.files.settle(game)
        val progress: (Float, String) -> Unit = { p, msg ->
            s.work.space.progress(key, p)
            s.jobs.update(key) { it.copy(progress = p, message = msg) }
        }
        /** The store said how big the game is: all of it, and what isn't here yet. */
        val size: (Long, Long) -> Unit = { total, missing ->
            val later = if (fits) null else laterSpace(game, recipe)
            s.work.space.claim(key, game.name, dir, missing, later?.let { (total - it.first).coerceAtLeast(0) } ?: 0, later?.second)
        }
        val request = requestFor(recipe, game)
        ownFolder(recipe, game)?.let { return copyOwnFiles(game, recipe, request, it, dir, key, progress) }
        check(!game.isUnowned) { "Choose the folder you have ${game.name} in: it isn't in your library, so there's nothing to download" }
        s.vault.forgetCopy(game)
        return when (game.store) {
            Store.STEAM -> {
                val branch = request.branch!!
                // Read before markStarted clears it. Steam's own install record is kept only while the files it describes
                // are still right; without it, every file is checked against Steam's list.
                val intact = intactSteamDownload(game, recipe, request, key)
                s.steamDownloads.download(
                    game.steamAppId!!, dir, recipe.steam.os, branch, recipe.steam.osArch, recipe.steam.depots,
                    files = fitted(recipe).steam.files,
                    previousRunCompleted = intact, onProgress = progress, onSize = size,
                    onReady = {
                        s.files.markStarted(game)
                        if (recipe.hadesAudio != null) HadesSetup.invalidate(ctx)
                    },
                )
                val build = SteamBuilds.read(dir, fitted(recipe).steam.files)
                // Without Steam's list the download still works; its files are just all checked again next time.
                if (build == null) dev.porthub.diagnostics.Log.w("PortHub", "Steam's file list for ${game.key} couldn't be read")
                val record = BuildRecord.of(request, build ?: StoreBuild(), accountOf(game), System.currentTimeMillis())
                val damaged = BuildCheck.damaged(record.build.files, contents = false) { locate(game, recipe, record, it) }
                check(damaged.isEmpty()) {
                    "Steam's download finished, but ${damaged.size} files are missing or incomplete (${damaged.first()}). Try again to fetch them."
                }
                if (build != null) removeStale(dir, SteamBuilds.read(dir)?.files)
                s.files.markDone(game, branch, record)
                "Downloaded and verified (branch: $branch)" + inspect(game, recipe, record)
            }
            Store.GOG, Store.EPIC -> {
                val store: StoreDownloader = if (game.store == Store.GOG) s.gog else s.epic
                check(request.platform in store.platforms) {
                    "${recipe.name} needs the game's ${request.platform.label} build, and PortHub can only download " +
                        "${store.platforms.joinToString { it.label }} files from ${game.store.label}"
                }
                s.files.markStarted(game)
                val build = store.download(game, request, dir, size, progress)
                removeStale(dir, build.files)
                // Read after the download: signing in again, or a first download since updating, has named the account by now.
                val record = BuildRecord.of(request, build, store.account, System.currentTimeMillis())
                s.files.markDone(game, record = record)
                "Downloaded and verified from ${game.store.label}" + inspect(game, recipe, record)
            }
            Store.BACKUP -> {
                s.files.markStarted(game)
                val msg = s.backups.import(game, recipe, dir, progress); s.files.markDone(game); msg
            }
        }
    }

    /**
     * Checks the player's own folder and copies what [recipe] needs from it to [dir], in place of a store's download. The
     * folder is only read, and nothing is copied before it's known to be the right game.
     */
    private suspend fun copyOwnFiles(
        game: LibraryGame, recipe: Recipe, request: BuildRequest, source: LocalSource, dir: java.io.File, key: String, progress: (Float, String) -> Unit,
    ): String {
        s.jobs.update(key) { it.copy(progress = null, message = "Looking through \"${source.name}\"") }
        val listing = try {
            s.vault.list(source) { n -> s.jobs.update(key) { it.copy(message = "Looking through \"${source.name}\": $n files") } }
        } catch (e: SourceGoneException) {
            // The copy from last time may still be here, whole.
            val record = s.files.record(game)
            if (record == null || !s.files.isDownloadedFor(game, request) || !s.vault.holds(game, source) ||
                BuildCheck.damaged(record.build.files, contents = false) { java.io.File(dir, it) }.isNotEmpty()) throw e
            return "\"${source.name}\" can't be opened now, so PortHub used the copy it already had"
        }
        listing.use { return copyListed(game, recipe, request, source, it, dir, key, progress) }
    }

    private suspend fun copyListed(
        game: LibraryGame, recipe: Recipe, request: BuildRequest, source: LocalSource, listing: Listing, dir: java.io.File, key: String,
        progress: (Float, String) -> Unit,
    ): String {
        s.jobs.update(key) { it.copy(message = "Checking your files") }
        val anyway = source.unchecked == recipe.id
        val build = LocalCheck.find(listing.files, recipe, request, game.name, anyway, listing::read)
        if (build.missing.isNotEmpty() && !anyway) check(
            askPlayer(
                key, "Some files are missing",
                "Your copy of ${game.name} doesn't have ${build.missing.joinToString()}, which ${recipe.name} looks for. It may be another " +
                    "version of the game, or not all of it. You can still set it up and try.",
                "Set up anyway",
            ),
        ) { "Your copy of ${game.name} doesn't have ${build.missing.joinToString()}. Your files weren't changed." }
        if (s.files.isDownloaded(game) && s.files.record(game)?.request?.local != true) check(
            askPlayer(
                key, "Replace the download?",
                "PortHub already has ${game.name} from ${game.store.label}. Setting up from your own files deletes that download. " +
                    "You can get it again from ${game.store.label}.",
                "Use my files",
            ),
        ) { "Your files weren't used: PortHub kept the download from ${game.store.label}" }
        s.files.markStarted(game)
        // First, so the space these take is free for the copy.
        removeStale(dir, build.files.map { FileEntry(it.path, it.size) })
        val files = s.vault.copy(game, source, listing, build, dir, progress)
        val record = BuildRecord.of(request, StoreBuild(files = files), account = null, savedAt = System.currentTimeMillis())
        s.files.markDone(game, request.branch, record)
        return (if (anyway) "Copied" else "Checked and copied") + " ${files.size} files from \"${source.name}\"" + inspect(game, recipe, record)
    }

    /** Whether [recipe] is set up from files the player uses although they didn't pass the check. */
    private fun usesUnchecked(game: LibraryGame, recipe: Recipe) = ownFolder(recipe, game)?.unchecked == recipe.id

    /** Asks a yes/no while the job [key] waits. */
    private suspend fun askPlayer(key: String, title: String, text: String, confirm: String): Boolean {
        s.jobs.update(key) { it.copy(progress = null, message = "Waiting for your answer…") }
        val answer = ask(title = title, text = text, confirm = confirm)
        return answer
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
        if (there != record.fingerprint) return file
        val root = java.io.File(s.placer.rootFor(recipe.data, s.files.dir(game)), target)
        // The game may have been a few folders deeper in the download (DataPlacer.planFiles).
        return generateSequence(path) { it.substringAfter('/', "").ifEmpty { null } }.take(4).map { java.io.File(root, it) }.firstOrNull { it.isFile }
            ?: java.io.File(root, path)
    }

    /** Deletes what an earlier build left in the download folder, which is PortHub's own: no saves or settings are there. */
    private fun removeStale(dir: java.io.File, files: List<FileEntry>?) {
        if (files.isNullOrEmpty()) return
        val stale = BuildCheck.stale(dir, files)
        stale.forEach { it.delete() }
        if (stale.isNotEmpty()) dev.porthub.diagnostics.Log.i("PortHub", "removed ${stale.size} files of an earlier build from $dir")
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
        if (why != null) dev.porthub.diagnostics.Log.i("PortHub", "checking every file of ${game.key}: $why")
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
            dev.porthub.diagnostics.Log.i("PortHub", "old download of ${game.key}: ${damaged.size} files don't match Steam's list")
            return null
        }
        // Whose account it was isn't known, so it isn't claimed.
        return BuildRecord.of(request, build, account = null, savedAt = System.currentTimeMillis())
            .also { s.files.markDone(game, request.branch, it) }
    }

    /**
     * Looks inside the download and throws, saying what's different, unless it's a build [recipe] works with. Returns what the player
     * should know about it, or "".
     */
    private fun inspect(game: LibraryGame, recipe: Recipe, record: BuildRecord): String {
        if (usesUnchecked(game, recipe)) return ". They didn't pass PortHub's check, so the game may not work"
        val unity = recipe.unity
        val found = BuildInspector.inspect(s.files.dir(game), unity?.dataDir)
            .let { if (recipe.dotNetRunner) it.copy(framework = dev.porthub.builds.DotNetFile.framework(s.files.dir(game))) else it }
        BuildCheck.requirePlatform(found, record.request, game.name)
        if (unity != null) BuildCheck.requireUnity(found, unity.player.version, unity.il2cpp != null, game.name)
        if (recipe.gameMakerRunner) BuildCheck.requireBytecode(found, game.name)
        BuildCheck.requirePortable(found, game.name)
        if (recipe.builds.isNotEmpty()) {
            val variant = BuildCheck.match(recipe.builds, record, found, { locate(game, recipe, record, it) }, game.name)
            dev.porthub.diagnostics.Log.i("PortHub", "${recipe.id}: build ${variant.id}")
        }
        val tested = s.files.tested(game, recipe.id, record) { BuildCheck.tested(recipe.tested, record.build.files) { locate(game, recipe, record, it) } }
        if (tested == null) return ""
        dev.porthub.diagnostics.Log.i("PortHub", "${recipe.id}: ${game.store.label} copy, " + if (tested) "same code as a tested version" else "a version that isn't tested")
        return if (tested) "" else ". PortHub hasn't tested this version of ${game.name}, so it may not work"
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
            ?: (if (game.store == Store.STEAM && !request.local) adoptSteamDownload(game, recipe, request, key) else null)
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

    /** What providers use to set up [recipe] ([dev.porthub.providers.SetupHost]). [setup] is the job the player follows. */
    private inner class Host(
        override val game: LibraryGame, override val recipe: Recipe, private val setup: String,
    ) : SetupHost {
        override val folder = folderName(game)
        override val unity = object : UnityTools {
            override fun needsTerms(spec: dev.porthub.ports.UnitySpec): Boolean {
                val needsLibs = spec.classLibs?.let { !s.unityClassLibs.isReady(it) } ?: false
                return !s.unityPlayer.termsAccepted && (!s.unityPlayer.isReady(spec.player) || needsLibs)
            }

            override fun acceptTerms() { s.unityPlayer.termsAccepted = true }

            override suspend fun build(recipe: Recipe, folder: String, from: GameBuild) =
                s.unityBuilder.build(recipe, from.files, folder, from.unchanged, fromSteam = game.store != Store.GOG && game.store != Store.EPIC, from.progress)
        }

        override val runner = object : dev.porthub.providers.RunnerTools {
            override var placed: Boolean
                get() = inPlace(recipe)
                set(value) {
                    when {
                        recipe.macos != null -> s.macBuilder.setPlaced(recipe, value)
                        recipe.godot != null -> s.godotBuilder.setPlaced(recipe, value)
                        recipe.keepDriving != null -> s.keepDrivingBuilder.setPlaced(recipe, value)
                        recipe.itb != null -> s.itbBuilder.setPlaced(recipe, value)
                    }
                }
            override suspend fun build(progress: (Float?, String) -> Unit) = when {
                recipe.macos != null -> s.macBuilder.build(recipe, progress)
                recipe.godot != null -> s.godotBuilder.build(recipe, progress)
                recipe.keepDriving != null -> s.keepDrivingBuilder.build(recipe, progress)
                recipe.itb != null -> s.itbBuilder.build(recipe, progress)
                else -> error("${recipe.name} has no own runner")
            }
            override suspend fun sendDriver() { if (recipe.drivers) this@Actions.sendDriver(recipe) }
        }

        override val hades = object : dev.porthub.providers.HadesTools {
            private fun plan() = s.placer.plan(s.files.dir(game), fitted(recipe).data)
            override fun incompatibility() = HadesSetup.incompatibility(ctx)
            override fun filesKnown(): Boolean {
                if (!s.files.isDownloadedFor(game, requestFor(recipe, game))) return false
                return HadesSetup.canReuse(ctx, plan()).also { known ->
                    if (!known) s.files.markStarted(game) // Force chunk checks instead of trusting Steam's install record.
                }
            }
            override suspend fun build(progress: (Float?, String) -> Unit) =
                HadesSetup.build(ctx, recipe, s.files.dir(game), plan(), s.embedBuilder, s.icons, progress)
            override suspend fun install(apk: java.io.File) = installHades(apk, key(SetupPart.APP), setup)
        }

        override val embed = object : dev.porthub.providers.EmbedTools {
            private var bytes = 0L
            private val port get() = requireNotNull(s.installer.packageNameOf(s.embedBuilder.baseApk(recipe))) { "Not a valid APK" }

            override suspend fun build(progress: (Float?, String) -> Unit): java.io.File {
                val key = key(SetupPart.APP)
                checkedBuild(game, recipe, key)
                val plan = s.placer.plan(s.files.dir(game), recipe.data)
                check(plan.missing.isEmpty()) { "Missing ${plan.missing.joinToString()}. Is the download complete?" }
                val files = s.embedBuilder.embedded(plan, requireNotNull(recipe.embed))
                bytes = files.sumOf { it.first.length() }
                // The unsigned build and the signed copy exist together for a moment.
                val free = ctx.cacheDir.usableSpace
                check(free > bytes * 2 + (200L shl 20)) {
                    "Needs about ${(bytes * 2) shr 30} GB free to build ${recipe.name}; there's ${free shr 30} GB"
                }
                downloadBaseApk(recipe, key)
                port // Not an app at all: say so before spending minutes on the build.
                return s.embedBuilder.build(recipe, files, progress)
            }

            override fun fromAuthor() = s.unityBuilder.signingCertificate()?.let { s.installer.signedByOtherKey(port, it) } ?: false
            override suspend fun uninstall() = s.installer.uninstall(port)

            override suspend fun install(apk: java.io.File): String {
                try {
                    installSaying(apk, key(SetupPart.APP))
                    s.installer.rememberPackage(recipe.id, port)
                    embedPrefs.edit().putLong(recipe.id, bytes).apply()
                } finally {
                    apk.delete()
                }
                return afterPlaced(game)
            }
        }

        /** The Build button is one job, so everything is said on it. */
        private fun key(part: SetupPart) = if (setup == apkKey(recipe)) setup else when (part) {
            SetupPart.APP -> apkKey(recipe)
            SetupPart.FILES -> dataKey(recipe)
        }

        override fun step(step: SetupStep) = s.journal.step(recipe.id, step)

        override fun say(message: String) = s.jobs.update(setup) { it.copy(message = message) }

        override fun progress(part: SetupPart, progress: Float?, message: String) =
            s.jobs.update(key(part)) { it.copy(progress = progress, message = message) }

        override suspend fun run(part: SetupPart, label: String, work: suspend () -> String) = track(key(part), label) { work() }

        override suspend fun ask(waiting: String, title: String, text: String, confirm: String, url: String?, urlLabel: String?): Boolean {
            progress(SetupPart.APP, null, waiting)
            val answer = this@Actions.ask(title, text, confirm, url, urlLabel)
            return answer
        }

        override suspend fun needsInstall() = needsInstall(recipe) || s.installer.forkUpdate(recipe.apk, s.installer.knownPackage(recipe)!!)

        override suspend fun installPort() = doInstall(recipe, key(SetupPart.APP))

        override suspend fun installCompanions() {
            for (app in missingCompanions(recipe)) {
                say("Installing ${app.name}, which ${recipe.name} runs in")
                track(apkKey(app), "Installing ${app.name}") { doInstall(app, it) }
            }
        }

        override suspend fun placeFiles() = doPlace(game, recipe, key(SetupPart.FILES))

        override suspend fun installBuilt(packageName: String, build: suspend (GameBuild) -> java.io.File) {
            val key = key(SetupPart.APP)
            val record = checkedBuild(game, recipe, key)
            val inputs = buildInputs(game, recipe, record)
            if (installedBefore(recipe, packageName, inputs)) return
            builtBefore(recipe, packageName, inputs)?.let { return installGameApp(game, recipe, packageName, it, inputs, key) }
            val target = requireNotNull(sharedTarget(game, recipe))
            record?.let { s.files.markPlacing(target, it) }
            val apk = build(GameBuild(s.files.dir(game), unchangedSince(game, target, record)) { p, m -> progress(SetupPart.APP, p, m) })
            record?.let { s.files.markPlacedBuild(target, it) }
            installGameApp(game, recipe, packageName, apk, inputs, key)
        }

        override suspend fun installMade(packageName: String, build: suspend ((Float?, String) -> Unit) -> java.io.File) {
            val key = key(SetupPart.APP)
            val apk = build { p, m -> progress(SetupPart.APP, p, m) }
            installGameApp(game, recipe, packageName, apk, buildInputs(game, recipe, s.files.record(game)), key)
        }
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

    /** Installs [apk], Hades built with PortHub's runner, and deletes it. [keys]: the jobs that show it; the last one is the setup. */
    private suspend fun installHades(apk: java.io.File, vararg keys: String) {
        try {
            s.jobs.update(keys.last()) { it.copy(cancellable = false) }
            check(installSaying(apk, *keys) == HadesSetup.PACKAGE)
        } finally {
            apk.delete()
        }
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
        s.jobs.state.first { it[restoreKey(recipe)]?.running != true }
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
            val answer = ask(
                title = "Replace the old ${game.name} app",
                text = "The ${game.name} app on this device was built by an earlier PortHub install, so Android won't " +
                    "update it. Uninstall it, then PortHub installs the new one. Saves in " +
                    "Internal storage/PortHub/${folderName(game)} are kept.",
                confirm = "Uninstall the old app"
            )
            check(answer) { "The old ${game.name} app is still installed, so the new one couldn't be installed" }
            check(s.installer.uninstall(packageName)) { "The old ${game.name} app wasn't uninstalled" }
        }
        keepInstalled(recipe, packageName, key)
        s.jobs.update(key) { it.copy(progress = null, message = "Confirm the install in Android's dialog…") }
        val installStarted = System.currentTimeMillis()
        val pkg = installSaying(apk, key)
        s.installer.rememberPackage(recipe.id, pkg)
        s.previousApps.commit(recipe.id, placedBuild(game, recipe))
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
            s.previousApps.discard(recipe.id)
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

    // ------------------------------------------------------------ going back to the previous app

    /** The game build the port's files are from now. */
    private fun placedBuild(game: LibraryGame, recipe: Recipe): String? =
        sharedTarget(game, recipe)?.let { s.files.placedBuild(it)?.fingerprint } ?: s.files.record(game)?.fingerprint

    /** Sets the installed app aside before a new one replaces it, when it's PortHub's and there's room. Never a reason not to install. */
    private suspend fun keepInstalled(recipe: Recipe, packageName: String, key: String) = withContext(Dispatchers.IO) {
        val ours = s.unityBuilder.signingCertificate()?.let(PortBridge::sha256)
        val app = s.installer.apkOf(packageName)
        if (app == null || ours == null || s.installer.signer(packageName) != ours) return@withContext
        s.jobs.update(key) { it.copy(progress = null, message = "Keeping the app you have now, so you can go back to it…") }
        runCatching {
            if (!s.previousApps.take(recipe.id, app, packageName, s.installer.versionOf(packageName), s.installer.updatedAt(packageName), s.installer::sha256))
                dev.porthub.diagnostics.Log.i("PortHub", "no room to keep the previous app of ${recipe.id}")
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            dev.porthub.diagnostics.Log.w("PortHub", "couldn't keep the previous app of ${recipe.id}", it)
        }
    }

    fun restoreKey(recipe: Recipe) = "restore:${recipe.id}"

    /** The app [recipe]'s game had before its last update, and whether it fits the game's files as they are now (null: not known). */
    class Previous(val app: dev.porthub.ports.PreviousApp, val fits: Boolean?, val installed: Boolean)

    fun previous(game: LibraryGame, recipe: Recipe): Previous? {
        val app = s.previousApps.get(recipe.id) ?: return null
        return Previous(app, dev.porthub.ports.PreviousApps.fits(app, placedBuild(game, recipe)), s.installer.isInstalled(app.packageName))
    }

    /** Puts the previous app back. The one it replaces is kept in turn, so the player can change their mind. */
    fun restorePrevious(game: LibraryGame, recipe: Recipe) = launchJob(restoreKey(recipe), "Going back to the previous version") { key ->
        val old = previous(game, recipe) ?: throw java.io.IOException("There's no previous version to go back to")
        check(old.fits != false) { "The game's files were updated since, so the previous version no longer fits them" }
        check(jobsOf(game, recipe).none(s.jobs::isRunning)) { "Wait for Set up to finish first" }
        check(portStatus(recipe)?.running != true) { "The game is open. Quit it, then try again." }
        val pkg = old.app.packageName
        val ours = s.unityBuilder.signingCertificate()?.let(PortBridge::sha256)
        check(ours != null && s.installer.signer(pkg) == ours) { "The installed app isn't the one PortHub set up" }
        val kept = s.previousApps.file(recipe.id)
        val out = java.io.File(java.io.File(ctx.cacheDir, "restore").apply { mkdirs() }, "${recipe.id}.apk")
        var saves: java.io.File? = null
        var back = false
        try {
            withContext(Dispatchers.IO) {
                check(s.installer.sha256(kept) == old.app.sha256) { "The previous version is damaged, so it wasn't installed" }
                // Two copies while signing, then Android's own.
                val need = kept.length() * 2 + (256L shl 20)
                check(out.parentFile!!.usableSpace > need) { "Going back needs ${dev.porthub.work.Space.size(need)} free on this device" }
                saves = backUpSaves(game, recipe)
            }
            // The same number as now: the next build is always higher.
            s.unityBuilder.withVersion(kept, out, s.installer.versionOf(pkg).toInt()) { p -> s.jobs.update(key) { it.copy(progress = p, message = "Getting the previous version ready…") } }
            keepInstalled(recipe, pkg, key)
            check(installSaying(out, key) == pkg)
            back = true
            // Without room to keep both, the one that's back in use isn't the previous one any more.
            if (!s.previousApps.setAside(recipe.id)) s.previousApps.delete(recipe.id)
            s.previousApps.commit(recipe.id, old.app.gameBuild)
        } catch (e: InstallNotConfirmedException) {
            throw java.io.IOException("The install wasn't confirmed, so the game is as it was", e)
        } finally {
            // Nothing changed, so there's nothing the copy protects from.
            if (!back) saves?.deleteRecursively()
            s.previousApps.discard(recipe.id)
            out.delete()
        }
        "The previous version is back"
    }

    fun deletePrevious(recipe: Recipe) = launchJob(restoreKey(recipe), "Deleting the previous version") {
        withContext(Dispatchers.IO) { s.previousApps.delete(recipe.id) }
        "Deleted the previous version"
    }

    /** Every job that changes [recipe]'s app or files. */
    private fun jobsOf(game: LibraryGame, recipe: Recipe) = listOf(setupKey(recipe), downloadKey(game), apkKey(recipe), dataKey(recipe))

    /** Where the game app keeps its saves, if that's a folder of its own. */
    private fun ownSaves(game: LibraryGame, recipe: Recipe): java.io.File? =
        recipe.macos?.let { s.macBuilder.homeDir(it) } ?: recipe.godot?.let { s.godotBuilder.savesDir(it) } ?: recipe.unity?.let { s.unityBuilder.savesDir(folderName(game)) }

    /** Copies the saves to the game's save backups, where the player can put them back. Null without any. */
    private fun backUpSaves(game: LibraryGame, recipe: Recipe): java.io.File? {
        val own = ownSaves(game, recipe) ?: return null
        // Backups are read from the folder that syncs, which can be inside the saves folder, or around it.
        val synced = s.placer.savesDir(recipe)?.takeIf { it.startsWith(own) || own.startsWith(it) }
        val from = if (synced != null && synced.startsWith(own)) synced else own
        val notSaves = (if (recipe.godot != null) dev.porthub.ports.GodotBuilder.CACHES else listOf("Mods")).map { java.io.File(own, it) }
        val files = from.walkTopDown().onEnter { it !in notSaves }.filter { it.isFile }.toList()
        if (files.isEmpty()) return null
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
        val to = java.io.File(saveBackups(game, recipe), "$stamp device")
        for (f in files) f.copyTo(java.io.File(to, f.relativeTo(synced ?: own).path), overwrite = true).setLastModified(f.lastModified())
        return to
    }

    // ------------------------------------------------------------ storage

    /** What PortHub downloads again when a build needs it. */
    private fun toolFolders() = listOf("unity", "embed", "directx", "fmod", "godot").map { java.io.File(ctx.filesDir, it) }

    /** What builds, downloads and updates leave in the cache. The rest of it belongs to parts of PortHub that have it open. */
    private fun temporaryFiles(): List<java.io.File> {
        val names = setOf("apks", "unitybuild", "macbuild", "godotbuild", "embed", "home-apps", "update", "hades-update", "hades-copy", "directx", "restore", "driver.zip")
        return ctx.cacheDir.listFiles().orEmpty().filter { it.name in names || (it.name.startsWith("unity-") && it.name.endsWith(".pkg")) }
    }

    /**
     * Everything PortHub and the games it set up take. Walks a lot of files: call it off the main thread. Downloads come
     * last, [onPart] by [onPart]: on an SD card that's busy they take most of a minute.
     */
    suspend fun storageUse(onPart: (dev.porthub.store.StorageUse) -> Unit) {
        val measure = dev.porthub.store.Measure
        // Asking Android where storage is takes a while, so once for the whole library.
        val roots = listOf(s.placer.sharedRoot()) + s.placer.cards()
        val downloads = s.files.stores()
        val downloaded = downloads.map { "${it.parentFile?.name}/${it.name}" }.toSet()
        fun has(game: LibraryGame) = "${game.store.name.lowercase()}/${game.id}" in downloaded
        val folders = roots.map { java.io.File(it, "PortHub") }
        val seen = HashSet<java.io.File>()
        val games = ArrayList<dev.porthub.store.GameUse>()
        // Copies of a game share its folders, so the one that's downloaded goes first.
        for (game in s.library.value.filter { !it.isPlaceholder }.sortedByDescending(::has)) {
            val recipes = s.recipes.forGame(game)
            if (recipes.isEmpty() && !has(game)) continue
            val bytes = gameBytes(game, recipes, roots, null, seen)
            if (has(game) || bytes.values.any { it > 0 }) games += dev.porthub.store.GameUse(game.key, game.name, bytes)
        }
        // Folders of games that aren't in the library now, such as those of a store that's signed out.
        for (folder in folders.flatMap { it.listFiles().orEmpty().toList() }.filter { it.isDirectory && seen.add(it) }) {
            val bytes = measure.folder(folder)
            if (bytes.values.sum() > 0) games += dev.porthub.store.GameUse(null, folder.name, bytes)
        }
        fun files(vararg names: String) = names.sumOf { measure.of(java.io.File(ctx.filesDir, it)) }
        val tools = toolFolders().sumOf { measure.of(it) }
        val temporary = temporaryFiles().sumOf { measure.of(it) }
        val drivers = files("drivers")
        val imported = files("imported", "system-files")
        // Downloads and previous apps in PortHub's own folder are counted with their games.
        val counted = files("previous") + downloads.filter { it.startsWith(ctx.filesDir) }.sumOf { measure.of(it) }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val own = measure.of(ctx.filesDir) + measure.of(ctx.cacheDir) - tools - temporary - drivers - imported - counted
        val common = mapOf(
            dev.porthub.store.SharedKind.TOOLS to tools, dev.porthub.store.SharedKind.TEMPORARY to temporary, dev.porthub.store.SharedKind.DRIVERS to drivers,
            dev.porthub.store.SharedKind.IMPORTED to imported, dev.porthub.store.SharedKind.OWN to own.coerceAtLeast(0),
        )
        fun tell(done: Boolean) = onPart(dev.porthub.store.StorageUse(games.filter { it.total > 0 }.sortedByDescending { it.total }, common, done))
        tell(downloads.isEmpty())
        val byKey = s.library.value.filter(::has).associateBy { "${it.store.name.lowercase()}/${it.id}" }
        // Internal storage first: it answers at once.
        downloads.sortedBy { d -> !d.startsWith(roots.first()) && !d.startsWith(ctx.filesDir) }.forEachIndexed { i, folder ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val size = measure.of(folder)
            val at = byKey["${folder.parentFile?.name}/${folder.name}"]?.let { g -> games.indexOfFirst { it.key == g.key } } ?: -1
            if (at >= 0) games[at] = games[at].with(dev.porthub.store.StorageKind.DOWNLOAD, size)
            else games += dev.porthub.store.GameUse(null, "A download not in your library (${folder.parentFile?.name} ${folder.name})", mapOf(dev.porthub.store.StorageKind.DOWNLOAD to size))
            tell(i == downloads.lastIndex)
        }
    }

    /** What [game] takes on this device. */
    fun gameBytes(game: LibraryGame, recipes: List<Recipe>) =
        gameBytes(game, recipes, listOf(s.placer.sharedRoot()) + s.placer.cards(), s.files.dir(game), HashSet())

    /** [roots]: the storage games are put on. [seen]: folders already counted, for games that share one. */
    private fun gameBytes(game: LibraryGame, recipes: List<Recipe>, roots: List<java.io.File>, download: java.io.File?, seen: MutableSet<java.io.File>): Map<dev.porthub.store.StorageKind, Long> {
        val measure = dev.porthub.store.Measure
        val out = HashMap<dev.porthub.store.StorageKind, Long>()
        fun add(kind: dev.porthub.store.StorageKind, bytes: Long) { if (bytes > 0) out.merge(kind, bytes, Long::plus) }
        if (download != null && seen.add(download)) add(dev.porthub.store.StorageKind.DOWNLOAD, measure.of(download))
        val own = roots.map { java.io.File(it, "PortHub/${folderName(game)}") }
        val placed = recipes.mapNotNull { r -> r.data.target?.takeIf { r.data.mode != "saf" } }.flatMap { t -> roots.map { java.io.File(it, t) } }
        // A port's folder inside the game's PortHub folder is counted with it.
        val folders = (own + placed.filter { p -> own.none { p.startsWith(it) } }).distinct()
        val saves = recipes.mapNotNull { s.placer.savesDir(it) }
        for (folder in folders) if (folder.isDirectory && seen.add(folder)) measure.folder(folder, saves).forEach(::add)
        for (dir in saves.distinct()) if (folders.none { dir.startsWith(it) } && seen.add(dir)) add(dev.porthub.store.StorageKind.SAVES, measure.of(dir))
        for (r in recipes) {
            val pkg = s.installer.knownPackage(r)
            if (pkg != null && seen.add(java.io.File("/app/$pkg"))) add(dev.porthub.store.StorageKind.APP, s.installer.appBytes(pkg))
            if (seen.add(java.io.File("/previous/${r.id}"))) add(dev.porthub.store.StorageKind.PREVIOUS, s.previousApps.bytes(r.id))
        }
        return out
    }

    val storageKey = "storage"

    fun clearShared(kind: dev.porthub.store.SharedKind) = launchJob(storageKey, "Freeing up space") { key ->
        check(s.jobs.state.value.none { (k, j) -> k != key && j.running }) { "Wait for PortHub's other work to finish first" }
        withContext(Dispatchers.IO) {
            val waiting = s.journal.waitingApps()
            val gone = when (kind) {
            dev.porthub.store.SharedKind.TOOLS -> toolFolders()
                // An app that's built but not installed yet saves the next try the whole build.
            dev.porthub.store.SharedKind.TEMPORARY -> temporaryFiles().flatMap { f -> f.walkBottomUp().filter { it.isFile && it !in waiting }.toList() }
                else -> emptyList()
            }
            gone.forEach { it.deleteRecursively() }
        }
        "Freed up the space"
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
                installSaying(apk, key, confirm = "Confirm the update in Android's dialog…")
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

    fun folderName(game: LibraryGame) =
        game.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "Game${game.id}" }

    /**
     * Installs [apk] and says on the jobs [keys] what's really happening: handing a game of gigabytes to Android takes a
     * while before there's a dialog to confirm, and so can what comes after it.
     */
    private suspend fun installSaying(apk: java.io.File, vararg keys: String, confirm: String = "Confirm the install in Android's dialog…"): String {
        fun say(progress: Float?, message: String) = keys.forEach { k -> s.jobs.update(k) { it.copy(progress = progress, message = message) } }
        say(null, "Getting the app ready to install…")
        return s.installer.install(apk, { say(it, "Getting the app ready to install…") }, { say(null, confirm) }).also { say(null, "Installed. Finishing up…") }
    }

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
            val pkg = installSaying(ready, key)
            s.installer.rememberPackage(recipe.id, pkg)
            s.installer.rememberRelease(pkg, apk.version)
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
        val answer = ask(
            title = "Replace ${recipe.name}",
            text = (if (recipe.apk.patch != null) "The author's own version of ${recipe.name} is installed. "
                else "The version of ${recipe.name} that PortHub fixed is installed. ") +
                "Android can't update one to the other, so it has to be uninstalled first. That deletes its saves and " +
                "the game files it imported.",
            confirm = "Uninstall and continue"
        )
        check(answer) { "${recipe.name} wasn't changed" }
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
        val found = s.placer.plan(s.files.dir(game), recipe.data, otherStore = game.store == Store.GOG || game.store == Store.EPIC).let { if (resumed) it.copy(missing = emptyList()) else it }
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
        // A folder of the player's own was asked about before it was copied.
        if (plan.missing.isNotEmpty() && record?.request?.local != true) check(
            askPlayer(
                key, "Some files are missing",
                "This copy of ${game.name} doesn't have ${plan.missing.joinToString()}, which ${recipe.name} looks for. It may be another " +
                    "version of the game. You can still set it up and try.",
                "Set up anyway",
            ),
        ) { "This copy of ${game.name} doesn't have ${plan.missing.joinToString()}. Your download was kept." }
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
            dev.porthub.diagnostics.Log.w("PortHub", "couldn't ask Steam which DLC is owned", it)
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
        // The player still has their own folder, so PortHub's copy of it has nothing left to do.
        if (s.files.record(game)?.request?.local == true) { s.files.delete(game); return "" }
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
        WorkService.start(ctx)
        val job = s.appScope.launch(dev.porthub.diagnostics.Log.during(key)) {
            try {
                track(key, label, block)
            } catch (_: Throwable) {
                // already recorded on the job by track()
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
        dev.porthub.diagnostics.Log.i("Jobs", "$label: started")
        try {
            val msg = block(key)
            PerfLog.record(ctx, key, "job", PerfLog.since(started), "label=${label.replace(' ', '_')} result=ok")
            dev.porthub.diagnostics.Log.i("Jobs", "$label: done. $msg")
            s.jobs.set(key, JobState(label, 1f, msg, running = false))
        } catch (t: Throwable) {
            PerfLog.record(ctx, key, "job", PerfLog.since(started), "label=${label.replace(' ', '_')} result=${if (t is kotlinx.coroutines.CancellationException) "cancelled" else "error"}")
            // Steam timeouts are CancellationExceptions too, but those are retried below this and reach here
            // as other errors; a cancellation that gets this far is the player pressing Cancel.
            val cancelled = t is kotlinx.coroutines.CancellationException
            if (cancelled) dev.porthub.diagnostics.Log.i("Jobs", "$label: cancelled") else dev.porthub.diagnostics.Log.e("Jobs", "$label: failed", t)
            s.jobs.set(key, JobState(label, null, if (cancelled) CANCELLED else "", running = false,
                error = if (cancelled) null else t.rootMessage()))
            throw t
        }
    }

    companion object {
        private const val STEAM_ANSWER_MS = 25_000L
        private const val NOT_MAPPED = "PortHub doesn't know this game's GOG saves yet."
        private const val SAVES_MOVED_ON = "The saves on this device changed meanwhile. Nothing was changed; try again."

        const val CANCELLED = "Cancelled"
        /** Long enough for a big library to load after a restart without a connection. */
        private const val LIBRARY_MS = 120_000L
        private const val IN_LINE_MS = 15_000L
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
