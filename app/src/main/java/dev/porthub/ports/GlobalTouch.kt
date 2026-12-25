package dev.porthub.ports

import android.content.Context
import dev.porthub.touch.TouchSettings
import dev.porthub.touch.TouchStore

/**
 * The touch controls belong to PortHub: one global layout kept here, delivered to every game whose own
 * layout hasn't been changed. A game with a per-game layout keeps it until the player switches it back
 * to the global one. The game apps keep their copy in the same `porthub_touch.json` format.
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

    /** Whether [pkg] has its own layout instead of following the global one. */
    fun custom(pkg: String): Boolean = prefs.getBoolean("custom:$pkg", false)

    fun setCustom(pkg: String, on: Boolean) { prefs.edit().putBoolean("custom:$pkg", on).apply() }

    /** The one-time adoption of an existing per-game layout into the global one has happened. */
    var migrated: Boolean
        get() = prefs.getBoolean("migrated", false)
        set(value) { prefs.edit().putBoolean("migrated", value).apply() }
}

/** What one sync round with a game app should do, given the JSON copies in play. Pure, so it can be tested. */
object GlobalTouchSync {
    enum class Action { NONE, KEEP_LOCAL, PUSH_GLOBAL }

    /**
     * [local] is what the game's app holds now, [last] what we last delivered to it (null: never), [global]
     * what PortHub holds, [standard] the built-in layout, and [custom] whether this game already keeps a
     * layout of its own. A game layout the player changed (or that was already custom) is kept; an untouched
     * copy takes the global layout.
     */
    fun decide(local: String, last: String?, global: String, standard: String, custom: Boolean): Action = when {
        local == global -> Action.NONE
        custom || (last != null && local != last) || (last == null && local != standard) -> Action.KEEP_LOCAL
        else -> Action.PUSH_GLOBAL
    }
}
