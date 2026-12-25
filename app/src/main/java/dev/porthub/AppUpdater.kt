package dev.porthub

import android.content.Context
import dev.porthub.diagnostics.Log
import dev.porthub.ports.ApkIdentity
import dev.porthub.ports.ApkInstaller
import dev.porthub.ports.InstallNotConfirmedException
import dev.porthub.ports.PortBridge
import dev.porthub.ports.PortJson
import dev.porthub.ports.ResolvedApk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Keeps PortHub itself up to date from its GitHub releases (github.com/PepePondo/PortHub). It checks the latest
 * release when PortHub starts (at most every few hours, if the player leaves it on) and offers the update; one tap
 * downloads the APK, checks it and hands it to Android's installer, which asks the player to confirm. Releases are signed with
 * the same key, so they install over the current version and keep everything.
 */
class AppUpdater(
    private val context: Context,
    private val http: OkHttpClient,
    private val installer: ApkInstaller,
    private val scope: CoroutineScope,
) {
    @Serializable
    internal data class Asset(val name: String, val browser_download_url: String, val size: Long = 0, val digest: String? = null)

    @Serializable
    internal data class Release(
        val tag_name: String = "",
        val name: String? = null,
        val body: String? = null,
        val html_url: String = "",
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<Asset> = emptyList(),
    )

    /** What changed in one version, in Markdown. */
    data class Notes(val version: String, val text: String, val page: String)

    @Serializable
    data class Update(val version: String, val notes: String, val page: String, val apk: ResolvedApk, val size: Long)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val version: String) : State
        data class Available(val update: Update) : State
        data class Downloading(val update: Update, val progress: Float?) : State
        data class Failed(val message: String, val update: Update? = null) : State
    }

    private val prefs = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val _whatsNew = MutableStateFlow<List<Notes>>(emptyList())

    /** The versions the "What's new" window shows, newest first. Empty: it's closed. */
    val whatsNew: StateFlow<List<Notes>> = _whatsNew

    val currentVersion: String = BuildConfig.VERSION_NAME

    /** This is an early build for supporters. It only ever updates to a Stable release that's newer than itself. */
    val preview: Boolean = isPreview(currentVersion)

    /** Check for updates when PortHub starts. On by default. */
    var autoCheck: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(v) = prefs.edit().putBoolean(KEY_AUTO, v).apply()

    /** The version the player said "Later" to: the library doesn't show it again (Accounts still does). */
    var dismissed: String?
        get() = prefs.getString(KEY_DISMISSED, null)
        set(v) = prefs.edit().putString(KEY_DISMISSED, v).apply()

    /**
     * On the first start after an update: gets the notes of every version since the one the player had, however it was
     * updated. A new install shows none. Without a connection the next start tries again. Automatic checks off: PortHub
     * doesn't ask GitHub by itself, and Settings still has the notes.
     */
    fun showWhatsNewIfUpdated() {
        val seen = prefs.getString(KEY_SEEN, null)
        if (seen == currentVersion) return
        val updated = seen != null || context.packageManager.getPackageInfo(context.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime }
        if (!updated) { markSeen(); return }
        if (!autoCheck) return
        scope.launch {
            runCatching { newIn(releases(), seen, currentVersion) }
                .onSuccess { if (it.isEmpty()) markSeen() else _whatsNew.value = it }
                .onFailure { Log.w("AppUpdater", "couldn't get what's new", it) }
        }
    }

    /** Settings: the notes of the installed version. */
    fun openWhatsNew() {
        scope.launch {
            runCatching { newIn(releases(), null, currentVersion) }
                .onSuccess { if (it.isEmpty()) _state.value = State.Failed(if (preview) "The notes for this preview are in its post on Ko-fi." else "PortHub $currentVersion has no release notes on GitHub.") else _whatsNew.value = it }
                .onFailure { _state.value = State.Failed("Couldn't get the release notes: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun closeWhatsNew() { markSeen(); _whatsNew.value = emptyList() }

    private fun markSeen() = prefs.edit().putString(KEY_SEEN, currentVersion).apply()

    /** On start: checks if automatic checks are on and the last check was a while ago. */
    fun checkIfDue() {
        if (!autoCheck) return
        val last = prefs.getLong(KEY_LAST, 0)
        if (System.currentTimeMillis() - last < CHECK_EVERY_MS) {
            // Still show an update found by the last check, without asking GitHub again.
            kept(prefs.getString(KEY_FOUND, null), currentVersion)?.let { if (_state.value is State.Idle) _state.value = State.Available(it) }
            return
        }
        check()
    }

    fun check() {
        val s = _state.value
        if (s is State.Checking || s is State.Downloading) return
        _state.value = State.Checking
        scope.launch {
            _state.value = runCatching { fetch() }.fold(
                onSuccess = { u ->
                    prefs.edit().putLong(KEY_LAST, System.currentTimeMillis()).putString(KEY_FOUND, u?.let { PortJson.encodeToString(Update.serializer(), it) }).apply()
                    if (u != null) State.Available(u) else State.UpToDate(currentVersion)
                },
                onFailure = { State.Failed("Couldn't check for updates: ${it.message ?: it.javaClass.simpleName}") },
            )
        }
    }

    /** Downloads the update and starts Android's install. PortHub closes when the update is installed. */
    fun install(update: Update) {
        if (_state.value is State.Downloading) return
        _state.value = State.Downloading(update, 0f)
        scope.launch {
            runCatching {
                val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
                val file = installer.download(update.apk, dir) { p -> _state.value = State.Downloading(update, p) }
                try {
                    problemWith(file)?.let { error(it) }
                    _state.value = State.Downloading(update, null)
                    installer.install(file)
                } finally {
                    file.delete()
                }
            }.onFailure { e ->
                Log.w("AppUpdater", "update to ${update.version} failed", e)
                _state.value = State.Failed(
                    if (e is InstallNotConfirmedException) "The update wasn't confirmed, so you still have PortHub $currentVersion."
                    else "Update failed: ${e.message ?: e.javaClass.simpleName}",
                    update,
                )
            }.onSuccess {
                _state.value = State.UpToDate(update.version)
            }
        }
    }

    /** Why [apk] can't update this PortHub, or null when it can. */
    internal fun problemWith(apk: File): String? {
        val own = context.packageName
        @Suppress("DEPRECATION")
        val code = context.packageManager.getPackageInfo(own, 0).let {
            if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
        }
        return problem(installer.identityOf(apk), ApkIdentity(own, code, PortBridge.signers(context, own).toSet()))
    }

    private fun github(path: String): String {
        val req = Request.Builder().url("https://api.github.com/repos/$REPO/$path").header("Accept", "application/vnd.github+json").build()
        return http.newCall(req).execute().use { r ->
            check(r.isSuccessful) { "GitHub returned HTTP ${r.code}" }
            r.body.string()
        }
    }

    private suspend fun releases(): List<Release> = withContext(Dispatchers.IO) {
        PortJson.decodeFromString(ListSerializer(Release.serializer()), github("releases?per_page=30"))
    }

    private suspend fun fetch(): Update? = withContext(Dispatchers.IO) {
        val rel = PortJson.decodeFromString(Release.serializer(), github("releases/latest"))
        val version = rel.tag_name.removePrefix("v")
        if (rel.draft || rel.prerelease || !isNewer(version, currentVersion)) return@withContext null
        val apks = rel.assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val abi = if (android.os.Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") "x86_64" else "arm64"
        val asset = apks.firstOrNull { abi in it.name.lowercase() }
            ?: apks.firstOrNull { "universal" in it.name.lowercase() }
            ?: apks.singleOrNull()
            ?: error("PortHub $version has no APK for this device")
        Update(
            version = version,
            notes = rel.body.orEmpty().trim(),
            page = rel.html_url,
            apk = ResolvedApk(asset.browser_download_url, asset.name, rel.tag_name, sha256Of(asset.digest)),
            size = asset.size,
        )
    }

    companion object {
        const val REPO = "PepePondo/PortHub"
        private const val KEY_AUTO = "auto_check"
        private const val KEY_LAST = "last_check"
        private const val KEY_FOUND = "found_update"
        private const val KEY_DISMISSED = "dismissed_version"
        private const val KEY_SEEN = "notes_seen_version"
        private const val CHECK_EVERY_MS = 6L * 3600 * 1000

        /** The update an earlier check found, from [json], unless it has been installed since. */
        internal fun kept(json: String?, current: String): Update? =
            json?.let { runCatching { PortJson.decodeFromString(Update.serializer(), it) }.getOrNull() }?.takeIf { isNewer(it.version, current) }

        /** The notes from after [seen] up to [current], newest first. [seen] null (not known, or newer): only [current]'s. */
        internal fun newIn(releases: List<Release>, seen: String?, current: String): List<Notes> {
            val from = seen?.takeIf { isNewer(current, it) }
            return releases.filter { !it.draft && !it.prerelease && !it.body.isNullOrBlank() }
                .map { Notes(it.tag_name.removePrefix("v"), it.body.orEmpty().trim(), it.html_url) }
                .filter { n -> !isNewer(n.version, current) && if (from != null) isNewer(n.version, from) else !isNewer(current, n.version) }
                .sortedWith { a, b -> if (isNewer(a.version, b.version)) -1 else if (isNewer(b.version, a.version)) 1 else 0 }
        }

        /** The SHA-256 in GitHub's "sha256:…" digest. */
        internal fun sha256Of(digest: String?): String? =
            digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()

        /**
         * Android refuses these too, but only after the player has confirmed, and with a message that says little.
         * When a certificate can't be read, Android decides.
         */
        internal fun problem(update: ApkIdentity?, own: ApkIdentity): String? = when {
            update == null -> "the downloaded file isn't an app Android can read. Try again."
            update.packageName != own.packageName -> "the downloaded file is another app (${update.packageName}), so it wasn't installed."
            update.signers.isNotEmpty() && own.signers.isNotEmpty() && update.signers.none { it in own.signers } ->
                "the downloaded file is signed with another key than your PortHub, so it wasn't installed. " +
                    "If you installed PortHub from somewhere else, get it from its GitHub page."
            update.versionCode < own.versionCode -> "the downloaded file is older than your PortHub, so it wasn't installed."
            else -> null
        }

        fun isPreview(version: String) = '-' in version

        /** Compares versions: "0.2.0" is newer than "0.1.10", and "0.2.0" than "0.2.0-preview.10", which is newer than "0.2.0-preview.9". */
        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
            fun compare(a: List<Int>, b: List<Int>) = (0 until maxOf(a.size, b.size)).map { a.getOrElse(it) { 0 }.compareTo(b.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
            val main = compare(parts(candidate.substringBefore('-')), parts(current.substringBefore('-')))
            return when {
                main != 0 -> main > 0
                !isPreview(candidate) || !isPreview(current) -> !isPreview(candidate) && isPreview(current)
                else -> compare(parts(candidate.substringAfter('-')), parts(current.substringAfter('-'))) > 0
            }
        }
    }
}
