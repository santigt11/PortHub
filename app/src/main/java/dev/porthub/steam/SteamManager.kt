package dev.porthub.steam

import android.content.Context
import dev.porthub.diagnostics.Log
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.IChallengeUrlChanged
import `in`.dragonbra.javasteam.steam.handlers.steamapps.License
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesPlayerSteamclient.CPlayer_GetOwnedGames_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.Enums.EProtoAppType
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesFamilygroupsSteamclient.CFamilyGroups_GetFamilyGroupForUser_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesFamilygroupsSteamclient.CFamilyGroups_GetSharedLibraryApps_Request
import `in`.dragonbra.javasteam.rpc.service.FamilyGroups
import `in`.dragonbra.javasteam.rpc.service.Player
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfigurationBuilder
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.types.KeyValue
import `in`.dragonbra.javasteam.util.log.LogListener
import `in`.dragonbra.javasteam.util.log.LogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.serializer
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import dev.porthub.BuildConfig
import dev.porthub.security.KeystoreCipher
import dev.porthub.security.SecretCodec
import dev.porthub.security.getSecret
import dev.porthub.security.putSecret
import dev.porthub.security.sealLegacy
import java.io.File
import java.util.concurrent.TimeUnit

sealed interface SteamState {
    data object SignedOut : SteamState
    data object Connecting : SteamState
    data class ShowQr(val url: String) : SteamState
    data object Authenticating : SteamState
    data class SignedIn(val account: String) : SteamState
    data class Failed(val message: String) : SteamState
}

@Serializable
data class OwnedGame(
    val appId: Int,
    val name: String,
    val installDir: String?,
    val osList: String?,
    val branches: List<String>,
) {
    val headerUrl: String
        get() = "https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/$appId/header.jpg"
}

/** What we last learned about one owned app: its PICS sha and the game it parsed to (null = not a game). */
@Serializable
data class AppIndexEntry(val sha: String, val game: OwnedGame?)

/**
 * Owns the JavaSteam client. Callbacks are pumped on a dedicated thread; anything
 * that awaits a Steam job runs in [scope] so it never blocks that thread.
 *
 * Only the refresh token is stored (app-private SharedPreferences, encrypted with a
 * Keystore key, as is the Steam Guard machine data). The password,
 * when the password flow is used, is passed straight to Steam and never saved.
 */
class SteamManager(context: Context, private val scope: CoroutineScope) {

    private val prefs = context.getSharedPreferences("steam", Context.MODE_PRIVATE)
    private val secrets = SecretCodec(KeystoreCipher()).also { prefs.sealLegacy(it, KEY_TOKEN, KEY_GUARD) }
    private val cacheFile = File(context.filesDir, "library.json")
    private val appInfoDir = File(context.cacheDir, "appinfo").apply { mkdirs() }
    private val appIndexFile = File(context.filesDir, "steam_app_index.json")
    private val appIndexSer = kotlinx.serialization.builtins.MapSerializer(
        Int.serializer(), AppIndexEntry.serializer())
    @Volatile private var appIndex: Map<Int, AppIndexEntry> = emptyMap()

    private fun loadAppIndex() {
        appIndex = runCatching { LibraryJson.decodeFromString(appIndexSer, appIndexFile.readText()) }.getOrNull()
            // First run with the index: seed it from the cached game list so a data-less reply
            // from Steam can't wipe games we've already seen.
            ?: _library.value.associate { it.appId to AppIndexEntry("", it) }
    }

    private fun saveAppIndex() {
        runCatching { appIndexFile.writeText(LibraryJson.encodeToString(appIndexSer, appIndex)) }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val httpPool = Dispatchers.IO.limitedParallelism(16)

    // JavaSteam rotates depot chunks across every CDN host it gets from Steam (~16, each with its own TLS
    // connection). OkHttp's default pool keeps only 5 idle connections, so with 8 downloads most chunks find
    // their host's connection evicted and pay a fresh TCP slow start + TLS handshake, which on distant CDN
    // hosts costs >1 s per 1 MB chunk (~3.4 MiB/s instead of ~11 MiB/s). Keep one idle connection per host.
    private val steamDispatcher = Dispatcher().apply { maxRequestsPerHost = 8 }
    private val steamHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
        .dispatcher(steamDispatcher)
        .build()
    private val steamConfig = SteamConfigurationBuilder().apply { withHttpClient(steamHttpClient) }
    val client = SteamClient(steamConfig.build())
    private val callbacks = CallbackManager(client)
    private val user: SteamUser = client.getHandler(SteamUser::class.java)!!
    private val apps: SteamApps = client.getHandler(SteamApps::class.java)!!
    private val unified: SteamUnifiedMessages by lazy { client.getHandler(SteamUnifiedMessages::class.java)!! }
    private val player: Player by lazy { unified.createService(Player::class.java) }
    private val family: FamilyGroups by lazy { unified.createService(FamilyGroups::class.java) }

    val authenticator = UiAuthenticator()

    private val _state = MutableStateFlow<SteamState>(SteamState.SignedOut)
    val state: StateFlow<SteamState> = _state

    private val _library = MutableStateFlow<List<OwnedGame>>(emptyList())
    val library: StateFlow<List<OwnedGame>> = _library

    private val _libraryLoading = MutableStateFlow(false)
    val libraryLoading: StateFlow<Boolean> = _libraryLoading

    /** Last error JavaSteam's DepotDownloader logged; surfaced when a download stalls. */
    @Volatile var lastDownloadError: String? = null

    @Volatile private var licenses: List<License> = emptyList()

    // A cold refresh asks Steam for thousands of package and app records. Give a
    // foreground download a short head start before issuing more background batches.
    internal val depotPriority = DepotPriority()

    /** Cached library entries are visible before this connection receives its license list. */
    internal suspend fun awaitDownloadReady(status: (String) -> Unit): List<License> =
        waitForSteamDownload(status) {
            val state = _state.value
            check(state !is SteamState.Failed) { "Steam sign-in failed. Sign in again in Accounts." }
            check(wantOnline || hasSavedLogin) { "Sign in to Steam in Accounts to download games." }
            if (!client.isConnected && wantOnline && pending == null) reconnect()
            if (!client.isConnected || !loggedOn) null else licenses
        }

    private sealed interface Pending {
        data object Resume : Pending
        data object Qr : Pending
        data class Password(val user: String, val pass: String) : Pending
    }

    @Volatile private var pending: Pending? = null
    @Volatile private var wantOnline = false
    @Volatile private var loggedOn = false

    val online: Boolean get() = client.isConnected && loggedOn

    /**
     * Waits until the client is connected and logged on (it drops and reconnects on its own now and then).
     * Jobs started while disconnected fail at once with AsyncJobFailedException.
     */
    suspend fun awaitOnline(timeoutMs: Long = 30_000) {
        if (client.isConnected && loggedOn) return
        if (wantOnline) reconnect()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!(client.isConnected && loggedOn)) {
            check(System.currentTimeMillis() < deadline) { "Steam is offline or reconnecting. Try again in a moment." }
            delay(500)
        }
    }
    private val lastConnect = java.util.concurrent.atomic.AtomicLong(0)
    private val connecting = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Starts one connection attempt. JavaSteam's connect() asserts that no previous connection is left (and
     * crashes if two connects overlap, e.g. when rotating the activity calls resume() again while connecting).
     * Until a Connected/Disconnected callback arrives, no other connect() may run.
     */
    private fun reconnect() {
        if (!wantOnline || client.isConnected || connecting.get()) return
        val now = System.currentTimeMillis()
        if (now - lastConnect.get() < CONNECT_SPACING_MS) return
        startConnect()
    }

    private fun startConnect() {
        if (client.isConnected) {
            connecting.set(false)
            onConnected()
            return
        }
        if (!connecting.compareAndSet(false, true)) return
        lastConnect.set(System.currentTimeMillis())
        scope.launch {
            try {
                if (wantOnline && !client.isConnected) client.connect() else connecting.set(false)
            } catch (t: Throwable) {
                connecting.set(false)
                Log.w(TAG, "Steam connect failed", t)
                if (wantOnline && t !is kotlinx.coroutines.CancellationException) {
                    delay(3000)
                    reconnect()
                }
            }
        }
    }

    /**
     * Steam keeps one session per account and login ID, and logs the older one off when another signs in with
     * the same ID. Each install picks its own, so PortHub on two devices doesn't keep logging the other off.
     */
    private val loginId: Int
        get() = prefs.getInt(KEY_LOGIN_ID, 0).takeIf { it != 0 } ?: run {
            val id = kotlin.random.Random.nextInt(0x10000000, 0x7fffffff)
            prefs.edit().putInt(KEY_LOGIN_ID, id).apply()
            id
        }

    private var authJob: Job? = null

    init {
        LogManager.addListener(object : LogListener {
            override fun onLog(clazz: Class<*>, message: String?, throwable: Throwable?) {
                // JavaSteam's detailed log can include account details; keep it out of release builds' logcat.
                if (BuildConfig.DEBUG) Log.d("JavaSteam", "${clazz.simpleName}: $message", throwable)
            }
            override fun onError(clazz: Class<*>, message: String?, throwable: Throwable?) {
                Log.e("JavaSteam", "${clazz.simpleName}: $message", throwable)
                // A depot the account doesn't have (a language, an extra) is skipped; it's never why a download stalls.
                if (clazz.simpleName == "DepotDownloader" && message?.endsWith("is not available from this account.") != true) {
                    lastDownloadError = message ?: throwable?.rootMessage()
                }
            }
        })
        callbacks.subscribe(ConnectedCallback::class.java) { onConnected() }
        callbacks.subscribe(DisconnectedCallback::class.java) { onDisconnected(it) }
        callbacks.subscribe(LoggedOnCallback::class.java) { onLoggedOn(it) }
        callbacks.subscribe(LoggedOffCallback::class.java) { cb ->
            loggedOn = false
            licenses = emptyList()
            Log.i(TAG, "Logged off: ${cb.result}")
        }
        callbacks.subscribe(LicenseListCallback::class.java) { cb ->
            if (wantOnline && cb.result == EResult.OK) {
                licenses = cb.licenseList
                scope.launch { refreshLibrary() }
            }
        }
        if (hasSavedLogin) loadCachedLibrary()
        loadAppIndex()
        thread(name = "steam-callbacks", isDaemon = true) {
            while (true) {
                try {
                    callbacks.runWaitCallbacks(1000L)
                } catch (t: Throwable) {
                    Log.e(TAG, "callback loop", t)
                }
            }
        }
    }

    /** The account name last signed in with, for keeping it out of reports. */
    val savedAccount: String? get() = prefs.getString(KEY_ACCOUNT, null)
    val hasSavedLogin: Boolean get() = prefs.getString(KEY_TOKEN, null) != null

    /** Resume with the saved refresh token, if any. Called again by Compose after an activity recreation. */
    fun resume() {
        // Opening PortHub again mustn't sign in anew under a running download or call JavaSteam's connect() twice after rotation.
        if (!hasSavedLogin || (wantOnline && (loggedOn || pending != null))) return
        begin(Pending.Resume)
    }

    fun loginWithQr() = begin(Pending.Qr)

    fun loginWithPassword(user: String, pass: String) = begin(Pending.Password(user.trim(), pass))

    fun cancelLogin() {
        authJob?.cancel()
        pending = null
        wantOnline = false
        authenticator.cancel()
        runCatching { client.disconnect() }
        _state.value = SteamState.SignedOut
    }

    fun logout() {
        prefs.edit().clear().apply()
        wantOnline = false
        runCatching { user.logOff() }
        runCatching { client.disconnect() }
        licenses = emptyList()
        cacheFile.delete()
        appIndexFile.delete()
        appIndex = emptyMap()
        _library.value = emptyList()
        _state.value = SteamState.SignedOut
    }

    private fun begin(p: Pending) {
        licenses = emptyList()
        pending = p
        wantOnline = true
        _state.value = SteamState.Connecting
        // connect() resolves the CM server list over HTTP, so keep it off the main thread.
        if (client.isConnected) onConnected() else startConnect()
    }

    private fun onConnected() {
        connecting.set(false)
        when (val p = pending) {
            Pending.Resume -> {
                val token = prefs.getSecret(secrets, KEY_TOKEN)
                if (token == null) {
                    pending = null
                    wantOnline = false
                    runCatching { client.disconnect() }
                    _state.value = SteamState.Failed("The saved Steam sign-in can't be read any more. Please sign in again.")
                    return
                }
                _state.value = SteamState.Authenticating
                logOnWithToken(prefs.getString(KEY_ACCOUNT, "")!!, token)
            }
            Pending.Qr -> {
                authJob?.cancel()
                authJob = scope.launch { runQr() }
            }
            is Pending.Password -> {
                authJob?.cancel()
                authJob = scope.launch { runPassword(p) }
            }
            null -> {
                // Reconnected after a drop while signed in.
                val token = prefs.getSecret(secrets, KEY_TOKEN)
                if (wantOnline && token != null) logOnWithToken(prefs.getString(KEY_ACCOUNT, "")!!, token)
            }
        }
    }

    private suspend fun runQr() {
        try {
            val details = AuthSessionDetails().apply {
                deviceFriendlyName = DEVICE_NAME
                persistentSession = true
            }
            val session = client.authentication.beginAuthSessionViaQR(details).await()
            _state.value = SteamState.ShowQr(session.challengeUrl)
            session.challengeUrlChanged = IChallengeUrlChanged { s ->
                s?.let { _state.value = SteamState.ShowQr(it.challengeUrl) }
            }
            val result = session.pollingWaitForResult().await()
            _state.value = SteamState.Authenticating
            saveLogin(result.accountName, result.refreshToken, result.newGuardData)
            logOnWithToken(result.accountName, result.refreshToken)
        } catch (t: Throwable) {
            fail("QR sign-in failed", t)
        }
    }

    private suspend fun runPassword(p: Pending.Password) {
        try {
            _state.value = SteamState.Authenticating
            val details = AuthSessionDetails().apply {
                username = p.user
                password = p.pass
                deviceFriendlyName = DEVICE_NAME
                persistentSession = true
                guardData = prefs.getSecret(secrets, KEY_GUARD)
                authenticator = this@SteamManager.authenticator
            }
            val session = client.authentication.beginAuthSessionViaCredentials(details).await()
            val result = session.pollingWaitForResult().await()
            saveLogin(result.accountName, result.refreshToken, result.newGuardData)
            logOnWithToken(result.accountName, result.refreshToken)
        } catch (t: Throwable) {
            fail("Sign-in failed", t)
        } finally {
            authenticator.cancel()
        }
    }

    private fun logOnWithToken(account: String, token: String) {
        val details = LogOnDetails().apply {
            username = account
            accessToken = token
            shouldRememberPassword = true
            loginID = loginId
            machineName = DEVICE_NAME
        }
        user.logOn(details)
    }

    private fun onLoggedOn(cb: LoggedOnCallback) {
        pending = null
        if (cb.result == EResult.OK) {
            loggedOn = true
            _state.value = SteamState.SignedIn(prefs.getString(KEY_ACCOUNT, "") ?: "")
            return
        }
        Log.w(TAG, "logon failed: ${cb.result} / ${cb.extendedResult}")
        if (cb.result in TOKEN_REJECTED) prefs.edit().remove(KEY_TOKEN).apply()
        wantOnline = false
        runCatching { client.disconnect() }
        _state.value = SteamState.Failed("Steam refused the sign-in (${cb.result}). Please sign in again.")
    }

    private fun onDisconnected(cb: DisconnectedCallback) {
        connecting.set(false)
        Log.i(TAG, "disconnected, userInitiated=${cb.isUserInitiated}")
        loggedOn = false
        licenses = emptyList()
        if (!cb.isUserInitiated && wantOnline) {
            // An auth session dies with its connection; a fresh one starts on reconnect.
            if (pending is Pending.Qr || pending is Pending.Password) authJob?.cancel()
            scope.launch {
                delay(3000)
                if (wantOnline && !client.isConnected) reconnect()
            }
        }
    }

    private fun saveLogin(account: String, token: String, guard: String?) {
        prefs.edit().apply {
            putString(KEY_ACCOUNT, account)
            putSecret(secrets, KEY_TOKEN, token)
            if (guard != null) putSecret(secrets, KEY_GUARD, guard)
        }.apply()
    }

    private fun fail(msg: String, t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) return
        Log.e(TAG, msg, t)
        wantOnline = false
        pending = null
        runCatching { client.disconnect() }
        _state.value = SteamState.Failed("$msg: ${t.rootMessage()}")
    }

    // ---------------------------------------------------------------- library

    /**
     * Licenses -> packages -> app ids -> app info, keeping only games.
     * A few PICS requests run at once; each must come back complete (failed/timed-out jobs are
     * retried, then the whole refresh aborts) so a partial answer can never replace the library.
     * Errors stay inside this function: it never throws, whichever scope calls it.
     */
    suspend fun refreshLibrary() {
        if (_libraryLoading.value) return
        _libraryLoading.value = true
        val started = System.currentTimeMillis()
        try {
            val sorted = withContext(Dispatchers.IO) { coroutineScope { loadLibrary() } }
            val previous = _library.value.size
            if (previous > 20 && sorted.size < previous / 2) {
                Log.w(TAG, "refresh returned ${sorted.size} games vs $previous before; keeping the old list")
                return
            }
            _library.value = sorted
            runCatching { cacheFile.writeText(LibraryJson.encodeToString(ListSerializer(OwnedGame.serializer()), sorted)) }
            Log.i(TAG, "library: ${licenses.size} licenses, ${sorted.size} games in ${System.currentTimeMillis() - started} ms")
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "library refresh failed; keeping the old list", t)
        } finally {
            _libraryLoading.value = false
        }
    }

    private suspend fun CoroutineScope.loadLibrary(): List<OwnedGame> {
        val gate = Semaphore(PARALLEL)

        val pkgRequests = licenses.map { PICSRequest(it.packageID, it.accessToken) }
        val appIds = pkgRequests.chunked(CHUNK).map { chunk ->
            async {
                gate.withPermit {
                    depotPriority.yieldLibrary()
                    val ids = ArrayList<Int>()
                    for (cb in productInfo(emptyList(), chunk)) for (pkg in cb.packages.values) {
                        var kv = pkg.keyValues
                        if (kv["appids"] == KeyValue.INVALID && kv.children.size == 1) kv = kv.children[0]
                        kv["appids"].children.forEach { c -> c.asInteger().takeIf { it > 0 }?.let(ids::add) }
                    }
                    ids
                }
            }
        }.awaitAll().flatten().toSortedSet()
        Log.i(TAG, "refresh: ${licenses.size} licenses -> ${appIds.size} app ids")

        val tokens = appIds.chunked(CHUNK).map { chunk ->
            async {
                gate.withPermit {
                    depotPriority.yieldLibrary()
                    retrying("access tokens") {
                        val job = apps.picsGetAccessTokens(chunk, emptyList())
                        job.timeout = JOB_TIMEOUT_MS
                        job.await().appTokens
                    }
                }
            }
        }.awaitAll().fold(HashMap<Int, Long>()) { acc, m -> acc.apply { putAll(m) } }

        val infos = java.util.concurrent.atomic.AtomicInteger()
        val fresh = java.util.concurrent.ConcurrentHashMap<Int, AppIndexEntry>()
        // On a new device Steam sends every app's full info, and JavaSteam parses a whole answer into KeyValue trees
        // before handing it over. Big games' trees run to hundreds of KB, so 3 x 200 at once filled the 512 MB heap
        // on a large library; smaller batches, fewer at a time, keep only what's being parsed in memory.
        val infoGate = Semaphore(APP_INFO_PARALLEL)
        appIds.chunked(APP_INFO_CHUNK).map { chunk ->
            async {
                infoGate.withPermit {
                    depotPriority.yieldLibrary()
                    val reqs = chunk.map { PICSRequest(it, tokens[it] ?: 0L) }
                    for (cb in productInfo(reqs, emptyList())) {
                        infos.addAndGet(cb.apps.size)
                        cb.apps.values.map { info ->
                            async(httpPool) {
                                val kv = appKeyValues(info)
                                // Steam often answers with only the sha (no data) for apps it has sent
                                // recently; keep what we already know about those.
                                if (kv.children.isNotEmpty()) fresh[info.id] = AppIndexEntry(info.shaHex(), parseGame(info.id, kv))
                            }
                        }.awaitAll()
                    }
                }
            }
        }.awaitAll()
        val old = appIndex
        val merged = HashMap<Int, AppIndexEntry>()
        var unknown = 0
        for (id in appIds) {
            val e = fresh[id] ?: old[id]
            if (e != null) merged[id] = e else unknown++
        }
        appIndex = merged
        saveAppIndex()
        val indexed = merged.values.mapNotNull { it.game }
        // On a device that has never seen these apps, Steam may still answer with only a sha (it sent them to the
        // account recently, e.g. to another device), so the index can't name them. Steam's own owned-games list
        // fills those in; they stay out of the index, so a later refresh still picks up their full app info.
        val fallback = if (unknown == 0) emptyList() else {
            val owned = runCatching { ownedGamesFallback() }
                .onFailure { Log.w(TAG, "owned-games fallback failed: ${it.message}") }.getOrDefault(emptyList())
            // Games shared through Steam Families are in the licenses too, but not in the owned-games list.
            val shared = runCatching { familyGamesFallback() }
                .onFailure { Log.w(TAG, "family-library fallback failed: ${it.message}") }.getOrDefault(emptyList())
            (owned + shared).filter { it.appId in appIds && merged[it.appId] == null }.distinctBy { it.appId }
        }
        val games = (indexed + fallback).distinctBy { it.appId }.sortedBy { it.name.lowercase() }
        Log.i(TAG, "refresh: ${tokens.size} tokens, ${infos.get()} app infos, ${fresh.size} with data, " +
            "$unknown never seen (${fallback.size} named by the owned-games list) -> ${games.size} games")
        return games
    }

    /** Names this device to Steam Cloud, so it can tell devices apart. Random, made once. */
    fun cloudClientId(): Long {
        prefs.getLong("cloud_client", 0).takeIf { it != 0L }?.let { return it }
        return (java.security.SecureRandom().nextLong() ushr 1).coerceAtLeast(1).also { prefs.edit().putLong("cloud_client", it).apply() }
    }

    /** Which of [appIds] Steam confirms this account may use. Throws when Steam doesn't answer. */
    suspend fun confirmedOwned(appIds: Collection<Int>): Set<Int> {
        awaitOnline()
        return appIds.filterTo(HashSet()) { id ->
            retrying("ownership of $id") {
                val job = apps.getAppOwnershipTicket(id)
                job.timeout = JOB_TIMEOUT_MS
                val result = job.await().result
                // These say Steam is struggling, not that the account lacks the app.
                if (result in listOf(EResult.Timeout, EResult.Busy, EResult.ServiceUnavailable)) throw java.io.IOException("ownership: $result")
                result == EResult.OK
            }
        }
    }

    /** The signed-in account's SteamID64, or null when not signed in. */
    fun steamId64(): Long? = client.steamID?.takeIf { it.isValid }?.convertToUInt64()

    /** Games in the user's Steam Family library (with names), or none if they aren't in a family. */
    private suspend fun familyGamesFallback(): List<OwnedGame> {
        val steamId = (client.steamID ?: return emptyList()).convertToUInt64()
        val group = retrying("family group") {
            val job = family.getFamilyGroupForUser(CFamilyGroups_GetFamilyGroupForUser_Request.newBuilder().setSteamid(steamId).build())
            job.timeout = JOB_TIMEOUT_MS
            val response = job.await()
            if (response.result != EResult.OK) throw java.io.IOException("family group: ${response.result}")
            response.body
        }
        if (group.isNotMemberOfAnyGroup || group.familyGroupid == 0L) return emptyList()
        return retrying("family library") {
            val request = CFamilyGroups_GetSharedLibraryApps_Request.newBuilder()
                .setFamilyGroupid(group.familyGroupid)
                .setSteamid(steamId)
                .setIncludeOwn(true)
                .setIncludeExcluded(false)
                .setIncludeNonGames(false)
                .build()
            val job = family.getSharedLibraryApps(request)
            job.timeout = JOB_TIMEOUT_MS
            val response = job.await()
            if (response.result != EResult.OK) throw java.io.IOException("family library: ${response.result}")
            response.body.appsList.filter { it.appType == EProtoAppType.k_EAppTypeGame && it.name.isNotBlank() }
                .map { OwnedGame(appId = it.appid, name = it.name, installDir = null, osList = null, branches = emptyList()) }
        }
    }

    /** Owned games (with names) from Steam's Player service; no depot details, which downloads look up themselves. */
    private suspend fun ownedGamesFallback(): List<OwnedGame> = retrying("owned games") {
        val request = CPlayer_GetOwnedGames_Request.newBuilder()
            .setSteamid((client.steamID ?: throw java.io.IOException("not signed in")).convertToUInt64())
            .setIncludeAppinfo(true)
            .setIncludePlayedFreeGames(true)
            .setIncludeFreeSub(true)
            .setSkipUnvettedApps(false)
            .build()
        val job = player.getOwnedGames(request)
        job.timeout = JOB_TIMEOUT_MS
        val response = job.await()
        if (response.result != EResult.OK) throw java.io.IOException("owned games: ${response.result}")
        response.body.gamesList.filter { it.name.isNotBlank() }
            .map { OwnedGame(appId = it.appid, name = it.name, installDir = null, osList = null, branches = emptyList()) }
    }

    /**
     * The URL of [appId]'s Steam client icon (the .ico Steam puts on desktop shortcuts, usually up to 256x256),
     * or null when Steam doesn't list one or can't be reached.
     */
    suspend fun clientIconUrl(appId: Int): String? = runCatching {
        awaitOnline()
        val token = retrying("access token") {
            val job = apps.picsGetAccessTokens(listOf(appId), emptyList())
            job.timeout = JOB_TIMEOUT_MS
            job.await().appTokens[appId] ?: 0L
        }
        val info = productInfo(listOf(PICSRequest(appId, token)), emptyList())
            .firstNotNullOfOrNull { it.apps[appId] } ?: return@runCatching null
        var kv = appKeyValues(info)
        if (kv["common"] == KeyValue.INVALID && kv.children.size == 1) kv = kv.children[0]
        val hash = kv["common"]["clienticon"].asString()?.takeIf { it.matches(Regex("[0-9a-f]{40}")) }
            ?: return@runCatching null
        "https://cdn.fastly.steamstatic.com/steamcommunity/public/images/apps/$appId/$hash.ico"
    }.onFailure { Log.w(TAG, "app $appId: no client icon: ${it.message}") }.getOrNull()

    /**
     * The files of [appId]'s current version as Steam ships them, without downloading the game. Only for somebody who owns it: Steam
     * gives nobody else a depot's key. Depots it refuses, such as those of an add-on the player doesn't have, are left out.
     */
    suspend fun originals(appId: Int, platform: dev.porthub.builds.Platform): dev.porthub.builds.OriginalList? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        awaitOnline()
        val token = apps.picsGetAccessTokens(listOf(appId), emptyList()).also { it.timeout = JOB_TIMEOUT_MS }.await().appTokens[appId] ?: 0L
        val info = productInfo(listOf(PICSRequest(appId, token)), emptyList()).firstNotNullOfOrNull { it.apps[appId] } ?: return@withContext null
        var kv = appKeyValues(info).let { if (it.children.isEmpty()) appKeyValues(info, byHash(info)) else it }
        if (kv["depots"] == KeyValue.INVALID && kv.children.size == 1) kv = kv.children[0]
        val depots = kv["depots"].children.mapNotNull { d ->
            val id = d.name?.toIntOrNull() ?: return@mapNotNull null
            val os = d["config"]["oslist"].asString().orEmpty()
            if (d["depotfromapp"] != KeyValue.INVALID || os.isNotEmpty() && platform.steam !in os.split(',')) return@mapNotNull null
            val public = d["manifests"]["public"]
            (public["gid"].asString() ?: public.asString())?.toULongOrNull()?.let { id to it }
        }.take(MAX_DEPOTS)
        if (depots.isEmpty()) {
            Log.w(TAG, "app $appId: no depots to compare with among ${kv["depots"].children.mapNotNull { it.name }}")
            return@withContext null
        }
        val content = client.getHandler(`in`.dragonbra.javasteam.steam.handlers.steamcontent.SteamContent::class.java)!!
        val servers = content.getServersForSteamPipe(null, null, this).await().filter { it.allowedAppIds.isEmpty() || appId in it.allowedAppIds }.take(3)
        val files = `in`.dragonbra.javasteam.steam.cdn.Client(client).use { cdn ->
            depots.flatMap { (depot, gid) ->
                try {
                    val key = apps.getDepotDecryptionKey(depot, appId).await().depotKey
                    val code = content.getManifestRequestCode(depot, appId, gid.toLong(), "public", null, this).await()
                    var last: Exception? = null
                    servers.firstNotNullOfOrNull { server ->
                        try { cdn.downloadManifest(depot, gid.toLong(), code.toULong(), server, key) } catch (e: java.io.IOException) { last = e; null }
                    }?.files ?: throw last ?: java.io.IOException("Steam named no server")
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException && !e.isSteamTimeout()) throw e
                    Log.w(TAG, "depot $depot of app $appId: no list: ${e.rootMessage()}")
                    emptyList()
                }
            }
        }.filter { `in`.dragonbra.javasteam.enums.EDepotFileFlag.Directory !in it.flags && it.linkTarget.isNullOrEmpty() }
        if (files.isEmpty()) null else dev.porthub.builds.OriginalList(
            dev.porthub.store.Store.STEAM, null,
            dev.porthub.vault.OriginalLists.byPath(files, { it.fileName }, { f -> dev.porthub.builds.Original(f.totalSize, f.fileHash.joinToString("") { "%02x".format(it) }) }),
        )
    }

    /** One PICS product-info request that must finish completely, with retries. */
    private suspend fun productInfo(
        appReqs: List<PICSRequest>, pkgReqs: List<PICSRequest>,
    ): List<`in`.dragonbra.javasteam.steam.handlers.steamapps.callback.PICSProductInfoCallback> =
        retrying("product info") {
            val job = apps.picsGetProductInfo(appReqs, pkgReqs)
            job.timeout = JOB_TIMEOUT_MS
            val rs = job.await()
            if (rs.failed || !rs.complete) throw java.io.IOException("PICS request incomplete (failed=${rs.failed})")
            rs.results
        }

    private suspend fun <T> retrying(what: String, block: suspend () -> T): T {
        var last: Throwable? = null
        repeat(3) { attempt ->
            try {
                return block()
            } catch (t: Throwable) {
                // A cancelled setup stops here; a cancelled Steam request (timeout or dropped connection) is retried
                // once Steam is back.
                if (t is kotlinx.coroutines.CancellationException && !t.isSteamTimeout()) throw t
                last = t
                Log.w(TAG, "$what attempt ${attempt + 1} failed: ${t.message ?: t.javaClass.simpleName}")
                delay(2000L * (attempt + 1))
                if (!client.isConnected || !loggedOn) runCatching { awaitOnline(60_000) }
            }
        }
        throw java.io.IOException("Steam $what failed after retries", last)
    }

    /** Where Steam keeps [info]'s data under its hash, for when it answers with the hash alone. */
    private fun byHash(info: `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSProductInfo): java.net.URI? =
        info.shaHash?.takeIf { it.size == 20 }?.let { java.net.URI("https://clientconfig.akamai.steamstatic.com/appinfo/${info.id}/sha/${it.joinToString("") { b -> "%02x".format(b) }}.txt.gz") }

    /** Big app infos arrive as an HTTP link (gzipped text KeyValues) instead of inline data. */
    private fun appKeyValues(info: `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSProductInfo, uri: java.net.URI? = info.httpUri): KeyValue {
        val inline = info.keyValues
        if (uri == null || !(info.isUseHttp || inline.children.isEmpty())) return inline
        return runCatching {
            // Cached by id + sha, so an unchanged app is never fetched twice.
            val cached = File(appInfoDir, uri.path.substringAfter("/appinfo/").replace('/', '_'))
            if (!cached.exists()) {
                val tmp = File(cached.path + ".part")
                uri.toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                tmp.renameTo(cached)
            }
            val kv = KeyValue()
            // The file ends in a zero byte, which the reader takes for another entry and gives up on.
            val text = java.util.zip.GZIPInputStream(cached.inputStream()).use { it.readBytes() }
            kv.readAsText(java.io.ByteArrayInputStream(text, 0, text.indexOfLast { it != 0.toByte() } + 1))
            kv
        }.getOrElse {
            Log.w(TAG, "app ${info.id}: couldn't fetch $uri: ${it.message}")
            inline
        }
    }

    private fun loadCachedLibrary() {
        if (!cacheFile.exists()) return
        runCatching {
            _library.value = LibraryJson.decodeFromString(ListSerializer(OwnedGame.serializer()), cacheFile.readText())
        }.onFailure { cacheFile.delete() }
    }

    private fun parseGame(appId: Int, root: KeyValue): OwnedGame? {
        var kv = root
        if (kv["common"] == KeyValue.INVALID && kv.children.size == 1) kv = kv.children[0]
        val common = kv["common"]
        val type = common["type"].asString()?.lowercase() ?: return null
        if (type != "game") return null
        val name = common["name"].asString() ?: return null
        val branches = kv["depots"]["branches"].children.mapNotNull { it.name }
        return OwnedGame(
            appId = appId,
            name = name,
            installDir = kv["config"]["installdir"].asString(),
            osList = common["oslist"].asString(),
            branches = branches,
        )
    }

    companion object {
        private const val TAG = "SteamManager"
        private const val KEY_ACCOUNT = "account"
        private const val KEY_TOKEN = "refresh_token"
        private const val KEY_GUARD = "guard_data"
        private const val DEVICE_NAME = "PortHub (Android)"
        private const val KEY_LOGIN_ID = "login_id"
        private const val CONNECT_SPACING_MS = 5_000L
        private const val CHUNK = 200
        private const val PARALLEL = 3
        private const val APP_INFO_CHUNK = 40
        private const val APP_INFO_PARALLEL = 2
        private const val JOB_TIMEOUT_MS = 60_000L
        private const val MAX_DEPOTS = 12
        private val LibraryJson = Json { ignoreUnknownKeys = true }
        private val TOKEN_REJECTED = setOf(
            EResult.InvalidPassword, EResult.AccessDenied, EResult.Expired, EResult.Revoked,
        )
    }
}

/**
 * The most specific message in the cause chain. A cause without a message (JavaSteam cancels a request
 * that Steam didn't answer in time, with no text) falls back to the nearest wrapper that says what failed.
 */
fun Throwable.rootMessage(): String {
    var t: Throwable = this
    var said: String? = message
    while (t.cause != null && t.cause !== t) {
        t = t.cause!!
        t.message?.let { said = it }
    }
    if (t is java.net.UnknownHostException) return "No internet connection, or the site can't be reached"
    if (t.message != null) return t.message!!
    val why = if (t is java.util.concurrent.CancellationException) "Steam didn't answer in time" else t.javaClass.simpleName
    return said?.let { "$it ($why)" } ?: "$why. Try again in a moment."
}

/** A Steam request that timed out (JavaSteam cancels it) rather than this coroutine being cancelled. */
suspend fun Throwable.isSteamTimeout(): Boolean =
    this is java.util.concurrent.CancellationException &&
        kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != false

private fun `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSProductInfo.shaHex(): String =
    shaHash?.joinToString("") { "%02x".format(it) } ?: ""

fun OwnedGame.toLibraryGame() = dev.porthub.store.LibraryGame(
    store = dev.porthub.store.Store.STEAM,
    id = appId.toString(),
    name = name,
    imageUrl = headerUrl,
    meta = mapOf("branches" to branches.joinToString(",")),
)

/** Null means connecting, an empty list means signed in and still syncing. */
internal suspend fun <T> waitForSteamDownload(
    status: (String) -> Unit,
    timeoutMs: Long = 90_000,
    snapshot: () -> List<T>?,
): List<T> {
    var previous: String? = null
    return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
        var ready = snapshot()
        while (ready.isNullOrEmpty()) {
            val message = if (ready == null) "Connecting to Steam…" else "Waiting for Steam game licenses…"
            if (message != previous) status(message)
            previous = message
            delay(250)
            ready = snapshot()
        }
        ready
    } ?: error("Steam did not finish syncing game licenses. Check your connection and Steam account.")
}

internal class DepotPriority {
    private val waiting = MutableStateFlow(0)

    fun start(scope: CoroutineScope): AutoCloseable {
        waiting.update { it + 1 }
        val released = java.util.concurrent.atomic.AtomicBoolean()
        fun release() {
            if (released.compareAndSet(false, true)) waiting.update { it - 1 }
        }
        val expiry = scope.launch {
            delay(15_000)
            release()
        }
        return AutoCloseable {
            release()
            expiry.cancel()
        }
    }

    suspend fun yieldLibrary() {
        if (waiting.value > 0) waiting.first { it == 0 }
    }
}
