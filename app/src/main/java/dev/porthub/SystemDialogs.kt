package dev.porthub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.porthub.diagnostics.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Android's own dialogs for installing and removing apps. Android ignores an app that opens one while it isn't on screen,
 * without an error, and some devices drop them. So PortHub's screen opens them ([dev.porthub.ui.SystemDialogHelper]), once
 * the player is there to see it, and offers to try again when nothing came of it.
 */
class SystemDialogs(private val ctx: Context) {
    /**
     * [title]: "Install Celeste". [intent] opens the dialog; [other] does it another way, for when the first shows nothing.
     * [busy]: the player said yes and Android is at work. [stop]: the player gives up.
     */
    class Request(val title: String, val intent: Intent, val other: Intent?, val busy: () -> Boolean, val stop: () -> Unit) {
        /** How often it was opened, and whether something ever came up in front of PortHub after that. */
        @Volatile var opened = 0
        @Volatile var seen = false

        /** The next try goes another way when the last one showed nothing. */
        fun next(): Intent = if (other != null && !seen && opened % 2 == 1) other else intent
    }

    private val _requests = MutableStateFlow<List<Request>>(emptyList())
    /** Waiting for the player, oldest first: one is shown at a time. */
    val requests: StateFlow<List<Request>> = _requests

    fun ask(request: Request) = _requests.update { it + request }
    fun close(request: Request) = _requests.update { it - request }

    /** Tells the player with a notification that [questions] or a dialog waits, while PortHub isn't on screen ([foreground]). */
    fun notifyWhenAway(scope: CoroutineScope, foreground: Flow<Boolean>, questions: Flow<String?>) = scope.launch {
        combine(foreground, requests, questions) { here, all, question -> if (here) null else all.firstOrNull()?.title ?: question }
            .distinctUntilChanged().collect { text -> runCatching { show(text) }.onFailure { Log.w("SystemDialogs", "no notification", it) } }
    }

    private fun show(text: String?) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (text == null) return nm.cancel(ID)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Setup needs you", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(text).setContentText("Tap to carry on in PortHub")
            .setContentIntent(open).setAutoCancel(true).build())
    }

    private companion object {
        const val CHANNEL = "needs_you"
        const val ID = 2
    }
}
