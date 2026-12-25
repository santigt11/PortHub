package dev.porthub.ports

import android.content.Context
import dev.porthub.touch.TouchSettings
import dev.porthub.touch.TouchStore

/**
 * The touch controls are PortHub's, not each game's: one layout, kept here in PortHub's own files
 * (the same `porthub_touch.json` format each game app keeps a copy of) and delivered to a game when
 * it is opened. What the player changes inside a game's quick menu comes back here the same way.
 */
class GlobalTouch(private val context: Context) {
    private val prefs = context.getSharedPreferences("global_touch_sync", Context.MODE_PRIVATE)
    private val file = java.io.File(context.filesDir, "porthub_touch.json")

    /** The global settings, or the standard Xbox layout when nothing has been kept yet. */
    fun load(): TouchSettings = TouchStore.load(context) ?: TouchSettings.standard()

    /** Whether a global layout has been kept (as opposed to falling back to the standard one). */
    fun kept(): Boolean = file.isFile

    fun save(settings: TouchSettings): Boolean = TouchStore.save(context, settings)

    /** The JSON last delivered to [pkg]'s app, so a later change there can be told from our own copy. */
    fun lastSynced(pkg: String): String? = prefs.getString(pkg, null)

    fun markSynced(pkg: String, json: String) { prefs.edit().putString(pkg, json).apply() }

    /** The one-time adoption of an existing per-game layout into the global one has happened. */
    var migrated: Boolean
        get() = prefs.getBoolean("migrated", false)
        set(value) { prefs.edit().putBoolean("migrated", value).apply() }
}

/** What one sync round with a game app should do, given the three JSON copies in play. Pure, so it can be tested. */
object GlobalTouchSync {
    enum class Action { NONE, ADOPT_LOCAL, PUSH_GLOBAL }

    /**
     * [local] is what the game's app holds now, [last] what we last delivered to it (null: never), [global]
     * what PortHub holds. A local copy that moved since we delivered it was edited in the game: it wins.
     * Anything else stale gets the global layout pushed into it.
     */
    fun decide(local: String, last: String?, global: String): Action = when {
        local == global -> Action.NONE
        last != null && local != last -> Action.ADOPT_LOCAL
        else -> Action.PUSH_GLOBAL
    }
}
