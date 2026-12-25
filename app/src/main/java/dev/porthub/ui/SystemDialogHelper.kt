package dev.porthub.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.porthub.PortHubApp
import dev.porthub.diagnostics.Log
import kotlinx.coroutines.delay

/**
 * Opens the Android dialog a setup waits for, and offers it again when PortHub is still in front a moment later: then Android
 * showed nothing, or the player closed it and Android didn't say so.
 */
@Composable
internal fun SystemDialogHelper() {
    val dialogs = PortHubApp.services.dialogs
    val request = dialogs.requests.collectAsStateWithLifecycle().value.firstOrNull() ?: return
    val activity = androidx.activity.compose.LocalActivity.current ?: return
    val owner = LocalLifecycleOwner.current
    var stuck by remember(request) { mutableStateOf(false) }
    var tries by remember(request) { mutableIntStateOf(0) }

    fun open() {
        val intent = request.next()
        request.opened++
        Log.i("SystemDialogs", "${request.title}: opening Android's dialog, try ${request.opened}")
        runCatching { activity.startActivity(intent) }.onFailure { Log.w("SystemDialogs", "${request.title}: can't open it", it) }
    }

    LaunchedEffect(request, tries) {
        // Runs again each time PortHub comes back to the front, and stops while something covers it.
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            stuck = false
            try {
                // Slow devices take a moment to bring it up.
                if (request.opened <= tries) { open(); delay(4_000) } else delay(2_000)
                while (request.busy()) delay(1_000)
                Log.w("SystemDialogs", "${request.title}: PortHub is still in front, " + if (request.seen) "not answered" else "nothing was shown")
                stuck = true
                kotlinx.coroutines.awaitCancellation()
            } finally {
                if (!stuck && owner.lifecycle.currentState != Lifecycle.State.RESUMED) request.seen = true
            }
        }
    }

    if (stuck) AlertDialog(
        onDismissRequest = {},
        title = { Text(request.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (request.seen) "Android asked, but it wasn't confirmed." else "Android should have asked you to confirm this, but it didn't show anything.")
                if (!request.seen && request.opened > 1) {
                    Text("Check in Android's settings that PortHub may install apps.")
                    if (Build.MANUFACTURER.equals("samsung", true)) Text(
                        "Samsung's Auto Blocker also stops installs from outside the app stores. You can see whether it's on in Settings, Security and privacy.",
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { stuck = false; tries = request.opened }, modifier = Modifier.focusRing()) { Text("Show it again") } },
        dismissButton = {
            if (!request.seen && request.opened > 1) TextButton(onClick = {
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))) }
            }, modifier = Modifier.focusRing()) { Text("Open settings") }
            TextButton(onClick = request.stop, modifier = Modifier.focusRing()) { Text("Stop") }
        },
    )
}
