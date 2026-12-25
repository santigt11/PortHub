package dev.porthub.store

/**
 * What PortHub can truthfully say about where a game comes from. Without a connected store it knows nothing, so it says nothing;
 * and a game that isn't in the connected ones may still be owned somewhere else.
 */
internal object Ownership {
    const val ELSEWHERE = "Not in your libraries"
    const val FILES = "Your own files"

    /** [connected]: a store is signed in. [ownFiles]: the player chose their own folder or zip for [game]. */
    fun label(game: LibraryGame, connected: Boolean, ownFiles: Boolean): String? = when {
        ownFiles -> FILES
        !game.isUnowned -> game.badge
        connected -> ELSEWHERE
        else -> null
    }
}
