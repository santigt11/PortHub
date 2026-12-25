package dev.porthub.ports

import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.store.Systems

/**
 * What a game's page offers.
 * [recipes]: hand-written recipes that fit this copy (including "unavailable" ones, which explain why not).
 * [generic]: catalog ports with no hand-written recipe, offered with a generic setup.
 * [consolePorts]: ports of a console release that share a store game's name; they need the console copy.
 */
data class PortOffers(
    val recipes: List<Recipe>,
    val generic: List<CatalogPort>,
    val consolePorts: List<CatalogPort>,
)

object Offers {
    // A game's offers don't change while the process lives (recipes are fixed, catalog matches are in the key):
    // recomputing them for the whole library every time the library screen came back made Back hitch.
    private val cache = java.util.concurrent.ConcurrentHashMap<String, PortOffers>()

    /** [matches] is the catalog's title match for [game] ([Catalog.matchesFor]). */
    fun forGame(game: LibraryGame, recipes: RecipeRepository, matches: List<CatalogPort>): PortOffers {
        val key = game.key + "|" + game.name + "|" + matches.joinToString(",") { it.id }
        cache[key]?.let { return it }
        // A port with any hand-written recipe is never offered generically: if none of its recipes fit this
        // game (another Steam app id, say), the title match was wrong.
        val store = isStoreGame(game)
        val ours = recipes.forGame(game)
        // The catalog can list a port twice. Ours may also be there to say that the port can't use this copy.
        val repos = ours.mapNotNullTo(HashSet()) { it.apk.repo?.lowercase() }
        val offers = PortOffers(
            recipes = ours,
            generic = matches.filter { it.id !in recipes.covered && it.githubRepo?.lowercase() !in repos && !(store && consoleOnly(it)) },
            consolePorts = if (store) matches.filter { consoleOnly(it) } else emptyList(),
        )
        cache[key] = offers
        return offers
    }

    fun isStoreGame(g: LibraryGame) = g.store != Store.BACKUP

    /**
     * The installers a game page shows first, and the rest. When any installer is [Recipe.automatic],
     * those lead and the others become "alternative installers"; otherwise all of them lead, in order.
     */
    fun primaryAndAlternatives(recipes: List<Recipe>): Pair<List<Recipe>, List<Recipe>> {
        // A recipe's own [Recipe.primary] wins; otherwise automatic installers lead when there are any.
        val leads = { r: Recipe -> r.primary ?: r.automatic }
        val lead = recipes.filter(leads)
        if (lead.isEmpty()) return recipes to emptyList()
        // Explicitly preferred installers first, then the automatic ones, each in recipe order.
        return lead.sortedBy { if (it.primary == true) 0 else 1 } to recipes.filterNot(leads)
    }

    /** The port was made from a console release only (Switch, Xbox 360, …), so PC store files don't fit it. */
    fun consoleOnly(p: CatalogPort) =
        p.originalSystems.isNotEmpty() && p.originalSystems.all { Systems.forCatalog(it) != null }
}
