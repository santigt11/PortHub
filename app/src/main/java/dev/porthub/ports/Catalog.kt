package dev.porthub.ports

import android.content.Context
import dev.porthub.diagnostics.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

@Serializable
data class CatalogDownload(val label: String = "", val url: String = "", val size: String? = null)

@Serializable
data class CatalogCover(val src: String? = null)

@Serializable
data class CatalogRelease(val version: String? = null, val date: String? = null)

@Serializable
data class CatalogLicense(val spdx: String? = null, val note: String? = null)

@Serializable
data class CatalogPort(
    val id: String,
    val title: String = "",
    val game: String = "",
    val platforms: List<String> = emptyList(),
    val status: String? = null,
    val sources: List<String> = emptyList(),
    val downloads: List<CatalogDownload> = emptyList(),
    val notes: String? = null,
    val originalSystems: List<String> = emptyList(),
    val cover: CatalogCover? = null,
    val noOriginalGameRequired: Boolean = false,
    /** PortHub's own extras only: which release asset is the APK, when a release has several (a regex). */
    val apkPattern: String? = null,
    val developers: List<String> = emptyList(),
    val release: CatalogRelease? = null,
    val license: CatalogLicense? = null,
    val genre: String? = null,
    val publisher: String? = null,
    /** On OpenPortsGames. False for PortHub's own extras, which have no page or facts there. */
    val listed: Boolean = true,
) {
    /** Who made it: as the catalog says, else the owner of its repository. */
    val developer: String? get() = developers.filter { it.isNotBlank() }.joinToString(", ").ifEmpty { githubRepo?.substringBefore('/') }

    /** "Beta". The extras' is only filled in, not checked, so they have none. */
    val state: String? get() = status?.takeIf { listed && it.isNotBlank() }?.replaceFirstChar { it.uppercase() }

    val apkUrl: String? get() = downloads.firstOrNull { it.url.lowercase().substringBefore('?').endsWith(".apk") }?.url

    /** "owner/repo" when the port's source is on GitHub (its releases usually carry the APK). */
    val githubRepo: String? get() = sources.firstNotNullOfOrNull {
        Regex("""^https://github\.com/([^/\s]+/[^/\s#?]+)""").find(it)?.groupValues?.get(1)?.removeSuffix(".git")
    }
}

@Serializable
private data class CatalogFile(val ports: List<CatalogPort> = emptyList())

/**
 * The OpenPortsGames catalog (https://openportsgames.com, data CC BY 4.0).
 * Only Android entries are kept. Cached on disk so the app works offline.
 */
class Catalog(private val context: Context, private val http: OkHttpClient) {
    private val cache = File(context.filesDir, "openportsgames.json")

    private val _ports = MutableStateFlow<List<CatalogPort>>(emptyList())
    val ports: StateFlow<List<CatalogPort>> = _ports

    @Volatile private var index = CatalogIndex(emptyList())

    suspend fun load(forceRefresh: Boolean = false) = withContext(Dispatchers.IO) {
        // A copy cut off while it was written (a flat battery) must not end PortHub at every start: get it again.
        if (cache.exists()) runCatching { parse(cache.readText()) }.onFailure { Log.w("Catalog", "the saved list can't be read", it); cache.delete() }
        val stale = !cache.exists() || System.currentTimeMillis() - cache.lastModified() > DAY
        if (forceRefresh || stale) {
            try {
                http.newCall(Request.Builder().url(URL).build()).execute().use { r ->
                    check(r.isSuccessful) { "HTTP ${r.code}" }
                    val body = r.body.string()
                    parse(body)
                    val part = File(cache.path + ".part")
                    part.outputStream().use { it.write(body.toByteArray()); it.fd.sync() }
                    check(part.renameTo(cache)) { "couldn't save the list" }
                }
            } catch (t: Throwable) {
                Log.w("Catalog", "refresh failed", t)
                // Offline since it was installed: the ports PortHub brings itself can still be browsed.
                if (_ports.value.isEmpty()) parse("{}")
            }
        }
    }

    /** Android ports found on GitHub that OpenPortsGames doesn't list yet (assets/extra_ports.json). */
    private val extras: List<CatalogPort> by lazy {
        runCatching {
            context.assets.open("extra_ports.json").use {
                PortJson.decodeFromString(CatalogFile.serializer(), it.readBytes().decodeToString()).ports.map { p -> p.copy(listed = false) }
            }
        }.getOrDefault(emptyList())
    }

    private fun parse(text: String) {
        val all = PortJson.decodeFromString(CatalogFile.serializer(), text).ports
        val catalogAndroid = all.filter { "android" in it.platforms }
        val listed = catalogAndroid.mapNotNull { it.githubRepo?.lowercase() }.toSet()
        // Once the catalog lists a repo as an Android port, its own entry wins. A repo it lists only for PC (e.g. a
        // recomp whose Android build came later) keeps the extra entry.
        val android = withoutUnlisted(catalogAndroid + extras.filter { it.githubRepo?.lowercase() !in listed })
        _ports.value = android
        index = CatalogIndex(android)
    }

    fun byId(id: String): CatalogPort? = _ports.value.firstOrNull { it.id == id }

    /** Android ports whose original game matches a Steam title. */
    fun matchesFor(steamName: String): List<CatalogPort> {
        // Screens ask as soon as the list changes, which can be before its index is there.
        val now = _ports.value
        if (index.ports !== now) index = CatalogIndex(now)
        return index.matchesFor(steamName)
    }

    companion object {
        const val URL = "https://openportsgames.com/api/ports.json"
        private const val DAY = 24L * 60 * 60 * 1000

        /**
         * Repositories (lowercase) PortHub doesn't offer, even when OpenPortsGames lists them. SlayTheAmethyst downloads
         * the paid game for people who don't own it and reports device data with no way to turn it off.
         */
        private val UNLISTED = setOf("modinmobilests/slaytheamethystmodded", "officialmelon/buckshot-roulette-mobile")

        internal fun withoutUnlisted(ports: List<CatalogPort>) = ports.filter { it.githubRepo?.lowercase() !in UNLISTED }

        /** Normalized trailers that don't change which game it is. */
        private val EDITION_SUFFIXES = setOf(
            "gameofyear", "goty", "gold", "complete", "deluxe", "hd", "anniversary", "directorscut",
            "ultimate", "collectors", "special", "plus", "redux", "steam", "pc",
        )
        /** Not "x": "Mega Man X" isn't "Mega Man 10". */
        private val ROMAN = mapOf(
            "ii" to "2", "iii" to "3", "iv" to "4", "v" to "5", "vi" to "6", "vii" to "7", "viii" to "8", "ix" to "9",
        )

        /** True when two store titles name the same game ("Morrowind GOTY Edition" ~ "Morrowind"). */
        fun sameGame(a: String, b: String) = sameKey(normalize(a), normalize(b))

        internal fun sameKey(x: String, y: String): Boolean {
            if (x == y) return x.isNotEmpty()
            val (long, short) = if (x.length >= y.length) x to y else y to x
            return short.length >= 4 && long.startsWith(short) && long.removePrefix(short) in EDITION_SUFFIXES
        }

        private val normalized = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** Kept once worked out: every list of games compares the same few thousand titles again and again. */
        fun normalize(name: String): String = normalized.getOrPut(name) { work(name) }

        private val MARKS = Regex("[™®©]")
        private val FILLER = Regex("""\b(the|edition|classic|remastered|definitive|enhanced)\b""")
        private val BETWEEN = Regex("[^a-z0-9]+")

        private fun work(name: String): String {
            val words = name.lowercase()
                .replace(MARKS, "")
                .replace(FILLER, " ")
                .split(BETWEEN)
                .filter { it.isNotEmpty() }
                .map { ROMAN[it] ?: it }
            return words.joinToString("")
        }

        /** The keys besides [key] itself that [sameKey] takes for the same game. */
        internal fun editionKeys(key: String): List<String> =
            (if (key.length >= 4) EDITION_SUFFIXES.map { key + it } else emptyList()) +
                EDITION_SUFFIXES.filter { key.endsWith(it) && key.length - it.length >= 4 }.map { key.removeSuffix(it) }
    }
}

/** Looks up catalog ports by their original game's title (no Android dependencies, so it's unit-testable). */
class CatalogIndex(val ports: List<CatalogPort>) {
    private val byGame = ports.groupBy { Catalog.normalize(it.game) }
    private val order = byGame.keys.withIndex().associate { (i, k) -> k to i }

    fun matchesFor(storeName: String): List<CatalogPort> {
        val key = Catalog.normalize(storeName)
        byGame[key]?.let { return it }
        // "Morrowind Game of the Year Edition" vs "Morrowind": allow a prefix match only when the
        // leftover is an edition label, so "Forza Horizon 4" doesn't match "Forza Horizon".
        return Catalog.editionKeys(key).filter { it in byGame }.sortedBy { order[it] }.flatMap { byGame.getValue(it) }
    }
}
