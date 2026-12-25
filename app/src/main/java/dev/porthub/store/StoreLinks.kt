package dev.porthub.store

import dev.porthub.ports.Recipe
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where a game is sold. The order is the one they're shown in: with little room, the first three are in view. */
@Serializable
enum class Shop(val label: String, val android: Boolean = false) {
    @SerialName("steam") STEAM("Steam"),
    @SerialName("gog") GOG("GOG"),
    @SerialName("google_play") GOOGLE_PLAY("Android", android = true),
    @SerialName("itch") ITCH("itch.io"),
    @SerialName("amazon") AMAZON("Amazon", android = true),
    @SerialName("site") SITE("Official site");

    /** Whether [url] is one product's page in this shop, not its front page or another address. */
    fun isProduct(url: HttpUrl): Boolean {
        val path = url.pathSegments.filter { it.isNotEmpty() }
        return url.isHttps && when (this) {
            STEAM -> url.host == "store.steampowered.com" && path.size >= 2 && path[0] == "app" && path[1].toIntOrNull() != null
            GOG -> url.host == "www.gog.com" && path.dropLast(1).lastOrNull() == "game"
            GOOGLE_PLAY -> url.host == "play.google.com" && url.encodedPath == "/store/apps/details" && !url.queryParameter("id").isNullOrBlank()
            ITCH -> url.host.endsWith(".itch.io") && path.size == 1
            AMAZON -> url.host == "www.amazon.com" && "dp" in path.dropLast(1)
            SITE -> true
        }
    }
}

/** One shop page of a game. */
@Serializable
data class StoreLink(val store: Shop, val url: String)

/** The pages `tools/store_links.py` found and checked, by Steam app id. */
@Serializable
data class StoreLinks(
    /** Apps Steam no longer sells. */
    val gone: Set<Int> = emptySet(),
    /** The game's name in its GOG address. */
    val gog: Map<Int, String> = emptyMap(),
    val itch: Map<Int, String> = emptyMap(),
) {
    /**
     * Where [game] can be bought, one page per shop. [recipes]: PortHub's installers for it. It says nothing about owning the game
     * or whether a port runs here, and needs no sign-in.
     */
    fun of(game: LibraryGame, recipes: List<Recipe>): List<StoreLink> {
        // Installers of one page can take different releases. The player's own comes first.
        val ids = (listOfNotNull(game.steamAppId) + recipes.flatMap { it.steamAppIds }).distinct()
        return buildList {
            // The player's own Steam copy has one page, on sale or not: another release would be the wrong one.
            (if (game.steamAppId != null) ids.take(1) else ids).firstOrNull { it !in gone }?.let { add(StoreLink(Shop.STEAM, "https://store.steampowered.com/app/$it/")) }
            ids.firstNotNullOfOrNull(gog::get)?.let { add(StoreLink(Shop.GOG, "https://www.gog.com/en/game/$it")) }
            ids.firstNotNullOfOrNull(itch::get)?.let { add(StoreLink(Shop.ITCH, it)) }
            recipes.firstNotNullOfOrNull { it.androidApp }?.let { add(StoreLink(Shop.GOOGLE_PLAY, "https://play.google.com/store/apps/details?id=$it")) }
            recipes.forEach { addAll(it.storeLinks) }
        }.filter { l -> l.url.toHttpUrlOrNull()?.let(l.store::isProduct) == true }.distinctBy { it.store }.sortedBy { it.store }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): StoreLinks = json.decodeFromString(serializer(), text)
    }
}
