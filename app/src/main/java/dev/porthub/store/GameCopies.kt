package dev.porthub.store

import dev.porthub.ports.Catalog
import dev.porthub.ports.Recipe

/**
 * Which library entries are the same game bought in more than one store.
 *
 * A game's id is its Steam app ("steam:504230"): it never changes, and most recipes name one. A GOG or Epic game gets
 * that id only when recipes tie its title to exactly one app. A recipe can cover several games (OpenXRay plays all three
 * S.T.A.L.K.E.R. games) or several releases of one, so sharing a recipe isn't enough.
 *
 * Nothing is saved under a game id. Favourites, play times and downloads stay under [LibraryGame.key] and are joined
 * when they're read, so a wrong or changed id can't lose or mix them up for good. Saves aren't joined at all.
 */
object GameCopies {
    /** Null: PortHub can't say for certain, so the entry stands for itself. */
    fun gameId(game: LibraryGame, recipes: List<Recipe>): String? {
        if (game.store == Store.BACKUP || game.isUnowned || game.isPlaceholder) return null
        game.steamAppId?.let { return "steam:$it" }
        val apps = recipes.filter { r -> r.backup == null && (listOfNotNull(r.game) + r.aliases).any { Catalog.sameGame(game.name, it) } }
            .flatMap { it.steamAppIds }.distinct()
        return apps.singleOrNull()?.let { "steam:$it" }
    }

    /**
     * For each game owned in several stores, the keys of all its copies, by the key of each. Two entries of one store
     * are different editions, so then none of that game's entries are joined.
     */
    fun of(library: List<LibraryGame>, recipes: List<Recipe>): Map<String, List<String>> =
        library.groupBy { gameId(it, recipes) }.filterKeys { it != null }.values
            .filter { g -> g.size > 1 && g.distinctBy { it.store }.size == g.size }
            .flatMap { g -> g.sortedBy { it.store }.map { it.key }.let { keys -> keys.map { it to keys } } }
            .toMap()

    /**
     * The copy that stands for the game: the one the player [chose] last, or else the one its port was set up from,
     * a downloaded one, one with a port PortHub can set up, and the first.
     */
    fun pick(keys: List<String>, chose: (String) -> Long, setUpAt: (String) -> Long, downloaded: (String) -> Boolean, hasPort: (String) -> Boolean): String =
        keys.maxWith(compareBy(chose).thenBy(setUpAt).thenBy(downloaded).thenBy(hasPort).thenByDescending { keys.indexOf(it) })
}
