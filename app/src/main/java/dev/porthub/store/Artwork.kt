package dev.porthub.store

import android.content.Context
import dev.porthub.diagnostics.Log
import dev.porthub.ports.Catalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** One game's pictures by shape, best first; a screen tries the next when one won't load. */
@Serializable
data class Art(
    /** Box art, 2:3. */
    val tall: List<String> = emptyList(),
    /** Store header, about 2.1:1. */
    val header: List<String> = emptyList(),
    /** The store's 16:9 picture. */
    val wide: List<String> = emptyList(),
    /** Very wide art without the name on it. */
    val hero: List<String> = emptyList(),
    val checked: Long = 0,
)

/**
 * Where every PC game's pictures come from, whichever store it was bought in: Steam, so a grid has one shape and
 * style. When Steam has no picture of a shape, the store whose own shape is closer goes first: GOG for box art
 * (0.71, Epic 0.75, Steam 0.67) and headers (2.16, Epic 1.78, Steam 2.14), Epic for 16:9.
 *
 * GOG and Epic games are matched to Steam by title, with the stores' public, signed-out search. The answers are kept
 * in a file, so each game is looked up about once a month.
 */
class Artwork(
    context: Context, private val http: OkHttpClient, private val scope: CoroutineScope,
    /** The Steam app a recipe names for this game, so its title needn't be searched for. */
    private val knownApp: (LibraryGame) -> Int?,
    /** These are looked up first: they're the ones the library shows. */
    private val hasPort: (LibraryGame) -> Boolean,
) {
    private val file = File(context.filesDir, "artwork.json")
    private val ser = MapSerializer(String.serializer(), Art.serializer())
    private val _found = MutableStateFlow(runCatching { json.decodeFromString(ser, file.readText()) }.getOrDefault(emptyMap()))
    val found: StateFlow<Map<String, Art>> = _found

    fun follow(library: Flow<List<LibraryGame>>) = scope.launch(Dispatchers.IO) {
        library.collectLatest { games ->
            // The stores' libraries arrive one after the other.
            delay(1_500)
            runCatching { lookUp(games) }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                Log.w(TAG, "artwork: ${it.message}")
            }
        }
    }

    private suspend fun lookUp(games: List<LibraryGame>) {
        val now = System.currentTimeMillis()
        val due = games.filter { it.store != Store.BACKUP && now - (_found.value[it.key]?.checked ?: 0) > KEEP_MS }
            .sortedByDescending(hasPort)
        val epic = games.filter { it.store == Store.EPIC }
        val (known, unknown) = due.map { it to (it.steamAppId ?: knownApp(it)) }.partition { it.second != null }
        for (batch in known.chunked(BATCH)) save(batch, epic, now)
        for ((game, _) in unknown) {
            save(listOf(game to steamApp(game.name)), epic, now)
            delay(PAUSE_MS)
        }
    }

    private suspend fun save(games: List<Pair<LibraryGame, Int?>>, epicGames: List<LibraryGame>, now: Long) {
        val steam = steamArt(games.mapNotNull { it.second }.distinct())
        val new = games.associate { (game, app) ->
            val s = steam[app] ?: Art()
            val epic = (game.takeIf { it.store == Store.EPIC } ?: epicGames.firstOrNull { sameTitle(it.name, game.name) })
                ?.let { Art(tall = listOfNotNull(it.meta["tall"]), wide = listOfNotNull(it.imageUrl)) }
            val gog = if (s.tall.any { !padded(it) } && s.header.isNotEmpty()) null else gogArt(game)
            game.key to merge(s, gog, epic, game.imageUrl).copy(checked = now)
        }
        _found.value = _found.value + new
        withContext(Dispatchers.IO) {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(ser, _found.value))
            tmp.renameTo(file)
        }
    }

    private fun steamArt(apps: List<Int>): Map<Int, Art> {
        if (apps.isEmpty()) return emptyMap()
        val ask = """{"ids":[${apps.joinToString(",") { """{"appid":$it}""" }}],"context":{"country_code":"US"},"data_request":{"include_assets":true}}"""
        val j = get("https://api.steampowered.com/IStoreBrowseService/GetItems/v1/", "input_json" to ask).jsonObject
        return parseSteam(j)
    }

    private fun steamApp(title: String): Int? {
        val j = get("https://store.steampowered.com/api/storesearch/", "l" to "english", "cc" to "US", "term" to searchTerm(title)).jsonObject
        return bestMatch(title, j.list("items").mapNotNull { i -> i.str("name")?.let { n -> i.str("id")?.toIntOrNull()?.let { n to it } } })
    }

    private fun gogArt(game: LibraryGame): Art? {
        val found = get(
            "https://catalog.gog.com/v1/catalog", "limit" to "10", "productType" to "in:game,pack", "query" to "like:" + searchTerm(game.name).replace(",", " "),
        ).jsonObject.list("products")
        val p = found.firstOrNull { game.store == Store.GOG && it.str("id") == game.id }
            ?: bestMatch(game.name, found.mapNotNull { p -> p.str("title")?.let { it to p } }) ?: return null
        return Art(tall = listOfNotNull(p.str("coverVertical")), wide = listOfNotNull(p.str("coverHorizontal")))
    }

    private fun get(url: String, vararg query: Pair<String, String>): kotlinx.serialization.json.JsonElement {
        val full = url.toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return http.newCall(Request.Builder().url(full).build()).execute().use { r ->
            // A search the store won't take finds nothing; being told to slow down, or a fault, is worth another try later.
            if (r.code == 400 || r.code == 404) {
                Log.w(TAG, "${full.host} won't search for \"${query.last().second.take(80)}\": ${r.body?.string()?.take(120)}")
                return@use JsonObject(emptyMap())
            }
            check(r.isSuccessful) { "${full.host} answered ${r.code}" }
            json.parseToJsonElement(r.body!!.string())
        }
    }

    companion object {
        private const val TAG = "Artwork"
        private const val KEEP_MS = 30L * 86_400_000
        private const val BATCH = 40
        private const val PAUSE_MS = 400L
        private const val STEAM = "https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/"
        private val json = Json { ignoreUnknownKeys = true }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        private fun JsonObject.list(k: String) = (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

        /** Until a game has been looked up: where Steam keeps most games' pictures, or the store's own. */
        fun guess(game: LibraryGame): Art {
            val own = listOfNotNull(game.imageUrl)
            val app = game.steamAppId ?: return Art(tall = own, header = own, wide = own, hero = own)
            return Art(
                tall = listOf("$STEAM$app/library_600x900.jpg") + own,
                header = own,
                wide = listOf("$STEAM$app/capsule_616x353.jpg") + own,
                hero = listOf("$STEAM$app/library_hero.jpg") + own,
            )
        }

        /** Steam makes this one itself for games without box art: the header with blurred bars. */
        internal fun padded(url: String) = url.endsWith("/portrait.png")

        internal fun parseSteam(answer: JsonObject): Map<Int, Art> =
            (answer["response"] as? JsonObject)?.list("store_items").orEmpty().mapNotNull { item ->
                val app = item.str("appid")?.toIntOrNull() ?: return@mapNotNull null
                val assets = item["assets"] as? JsonObject ?: return@mapNotNull null
                fun url(k: String) = listOfNotNull(assets.str(k)?.let { "$STEAM$app/$it" })
                app to Art(tall = url("library_capsule"), header = url("header"), wide = url("main_capsule"), hero = url("library_hero"))
            }.toMap()

        internal fun merge(steam: Art, gog: Art?, epic: Art?, own: String?): Art {
            val (made, real) = steam.tall.partition(::padded)
            val gogWide = gog?.wide.orEmpty()
            val epicWide = epic?.wide.orEmpty()
            val header = (steam.header + gogWide + epicWide + listOfNotNull(own)).distinct()
            return Art(
                tall = (real + gog?.tall.orEmpty() + epic?.tall.orEmpty() + made + header).distinct(),
                header = header,
                wide = (steam.wide + steam.header + epicWide + gogWide + listOfNotNull(own)).distinct(),
                hero = (steam.hero + header).distinct(),
            )
        }

        private fun plain(title: String) = title.replace(Regex("[™®©]"), "").replace("&", " and ").replace(Regex("""\([^)]*\)"""), " ")

        internal fun sameTitle(a: String, b: String) = Catalog.sameGame(plain(a), plain(b))

        /** Store searches want every word to match, so edition labels stay out. */
        internal fun searchTerm(title: String): String {
            val words = plain(title).replace(
                Regex("""\b(game of the year|goty|complete|gold|deluxe|ultimate|definitive|enhanced|anniversary|edition)\b""", RegexOption.IGNORE_CASE), " ",
            ).replace(Regex("[:\\-–—+]"), " ").replace(Regex("\\s+"), " ").trim()
            return words.ifEmpty { title }
        }

        /** The same title exactly if there is one, else one that differs by an edition label; never a sequel or DLC. */
        internal fun <T> bestMatch(title: String, found: List<Pair<String, T>>): T? {
            val key = Catalog.normalize(plain(title))
            return (found.firstOrNull { Catalog.normalize(plain(it.first)) == key && key.isNotEmpty() }
                ?: found.firstOrNull { sameTitle(it.first, title) })?.second
        }
    }
}
