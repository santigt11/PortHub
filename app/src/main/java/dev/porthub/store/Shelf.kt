package dev.porthub.store

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the player chose about a game: whether it's a favourite, which of its installed ports Play starts, and which
 * store's copy to use. Kept on the device only, per copy; a game owned in several stores ([GameCopies]) has several.
 */
class Shelf(context: Context) {
    private val prefs = context.getSharedPreferences("shelf", Context.MODE_PRIVATE)
    private val _favourites = MutableStateFlow(prefs.getStringSet("favourites", null).orEmpty().toSet())
    /** Game keys ([LibraryGame.key]). */
    val favourites: StateFlow<Set<String>> = _favourites

    /** [copies]: all of the game's keys, so taking it off the favourites takes every copy off. */
    fun setFavourite(game: String, on: Boolean, copies: List<String> = listOf(game)) {
        _favourites.value = if (on) _favourites.value + game else _favourites.value - game - copies.toSet()
        prefs.edit().putStringSet("favourites", _favourites.value).apply()
    }

    /** The id of the recipe Play starts, if one was chosen. */
    fun port(game: String): String? = prefs.getString("port_$game", null)
    fun setPort(game: String, recipe: String) = prefs.edit().putString("port_$game", recipe).apply()

    /** When the player last chose this copy over the game's others; 0: never. */
    fun chosenAt(game: String): Long = prefs.getLong("copy_$game", 0L)
    fun choose(game: String) = prefs.edit().putLong("copy_$game", System.currentTimeMillis()).apply()
}
