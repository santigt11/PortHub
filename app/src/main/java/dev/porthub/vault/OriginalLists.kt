package dev.porthub.vault

import android.content.Context
import dev.porthub.builds.BuildPaths
import dev.porthub.builds.OriginalList
import dev.porthub.builds.Originals
import dev.porthub.diagnostics.Log
import dev.porthub.epic.EpicClient
import dev.porthub.gog.GogClient
import dev.porthub.ports.Recipe
import dev.porthub.steam.SteamManager
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Finds the stores' own lists of a game's files. GOG publishes every version to anybody. Steam and Epic give only the current one, and
 * only to somebody who owns the game. PortHub brings the Steam versions it has seen ([Originals.parse]).
 */
class OriginalLists(private val context: Context, private val steam: SteamManager, private val gog: GogClient, private val epic: EpicClient) {
    private val gogProducts: Map<String, String> by lazy {
        runCatching { Json.parseToJsonElement(asset("gog_products.json")!!).jsonObject.mapValues { it.value.jsonPrimitive.content } }.getOrDefault(emptyMap())
    }

    private fun asset(name: String): String? = try {
        context.assets.open(name).use { it.readBytes().decodeToString() }
    } catch (e: java.io.FileNotFoundException) { null }

    /** The lists for [recipe]'s game. [owned]: the player's copies of it in their libraries. One that can't be had is left out. */
    suspend fun of(recipe: Recipe, owned: List<LibraryGame>): List<OriginalList> = coroutineScope {
        val gogId = owned.firstOrNull { it.store == Store.GOG }?.id ?: recipe.steamAppIds.firstNotNullOfOrNull { gogProducts["$it"] }
        val steamId = owned.firstNotNullOfOrNull { it.steamAppId }
        Log.i("PortHub", "original files of ${recipe.id}: GOG ${gogId ?: "unknown"}, Steam ${steamId ?: "not owned"}${if (steam.online) "" else ", not connected"}, owned ${owned.map { it.store }}")
        listOf(
            async { trying("GOG") { gogId?.let { gog.originals(it, recipe.platform) }.orEmpty() } },
            async {
                trying("Steam") {
                    steamId?.takeIf { steam.online }?.let { listOfNotNull(steam.originals(it, recipe.platform)) }.orEmpty()
                }
            },
            async {
                trying("Epic") { owned.firstOrNull { it.store == Store.EPIC }?.takeIf { epic.signedIn.value }?.let { listOf(epic.originals(it)) }.orEmpty() }
            },
            async { trying("PortHub") { recipe.steamAppIds.mapNotNull { asset("originals/$it.txt") }.map(Originals::parse) } },
        ).awaitAll().flatten()
    }

    private suspend fun trying(what: String, get: suspend () -> List<OriginalList>): List<OriginalList> = try {
        withTimeoutOrNull(WAIT_MS) { get() }.orEmpty()
    } catch (e: Exception) {
        if (e is CancellationException && kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.isActive != true) throw e
        Log.w("PortHub", "$what: no list of the original files", e)
        emptyList()
    }

    companion object {
        private const val WAIT_MS = 45_000L

        /** A list by path, as [Originals.compare] looks it up. The same path twice is the same file for another language or system. */
        fun <T> byPath(files: List<T>, path: (T) -> String, original: (T) -> dev.porthub.builds.Original) =
            files.groupBy({ BuildPaths.normalize(path(it)).lowercase() }, original).mapValues { it.value.distinct() }
    }
}
