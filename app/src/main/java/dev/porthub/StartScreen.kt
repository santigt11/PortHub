package dev.porthub

/**
 * PortHub's pages, and which one Back returns to: the last one of the list is on screen. The hub (Home, Library, Discover) is always
 * the first. No account is ever needed to get past a page.
 */
internal object StartScreen {
    const val SETUP = "setup"
    const val ACCOUNTS = "accounts"
    const val LIBRARY = "library"
    /** "Where are your games?": a store, PC files or console files. */
    const val ADD = "add"
    const val ADD_FILES = "add:files"
    /** The games that can be set up from files. */
    const val ADD_LIST = "add:list"
    const val ADD_CONSOLE = "add:console"
    /** What PortHub found in the chosen files. */
    const val ADD_CHECK = "add:check"

    /** How the first-run guide was left. */
    enum class After { STORES, FILES, CONSOLE, BROWSE, SKIP }

    /** [hasGames]: a store is signed in or console backups are added, from a version that may not have had the guide yet. */
    fun first(setupDone: Boolean, hasGames: Boolean) = if (setupDone || hasGames) LIBRARY else SETUP

    /** Back from a way to add games goes to the other ways. */
    fun afterSetup(how: After): List<String> = when (how) {
        After.STORES -> arrayListOf(LIBRARY, ADD, ACCOUNTS)
        After.FILES -> arrayListOf(LIBRARY, ADD, ADD_FILES)
        After.CONSOLE -> arrayListOf(LIBRARY, ADD, ADD_CONSOLE)
        After.BROWSE, After.SKIP -> arrayListOf(LIBRARY)
    }

    /** Another copy of a game takes the place of the one on screen, so Back doesn't walk through copies. */
    fun open(pages: List<String>, next: String): List<String> = when {
        pages.lastOrNull() == next -> pages
        // Choosing the game for files that were checked before: the new check replaces the old one.
        next == ADD_CHECK && next in pages -> ArrayList(pages.take(pages.indexOf(next) + 1))
        next.startsWith("game:") && pages.last().startsWith("game:") -> ArrayList(pages.dropLast(1) + next)
        else -> ArrayList(pages + next)
    }

    /** A game whose files are chosen: its page, right above the hub. */
    fun imported(gameKey: String): List<String> = arrayListOf(LIBRARY, "game:$gameKey")

    fun back(pages: List<String>): List<String> = if (pages.size > 1) ArrayList(pages.dropLast(1)) else arrayListOf(LIBRARY)
}
