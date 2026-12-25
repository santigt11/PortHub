package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.steam.GuardPrompt
import dev.porthub.steam.SteamManager
import dev.porthub.steam.SteamState

@Composable
fun LoginScreen(steam: SteamManager, state: SteamState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val prompt by steam.authenticator.prompt.collectAsStateWithLifecycle()

    Scaffold { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(24.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(dev.porthub.R.drawable.porthub_mark), null, Modifier.width(128.dp))
            Text("PortHub", style = MaterialTheme.typography.headlineLarge)
            Text(
                "Sign in to Steam to see which of your games have native Android ports.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state is SteamState.Connecting || state is SteamState.Authenticating) {
                Spacer(Modifier.height(24.dp))
                CircularProgressIndicator()
                Text(
                    when {
                        prompt == GuardPrompt.DeviceConfirmation -> "Approve this sign-in in the Steam Mobile app…"
                        state is SteamState.Connecting -> "Connecting to Steam…"
                        else -> "Signing in…"
                    }
                )
                TextButton(modifier = Modifier.buttonRing(), onClick = steam::cancelLogin) { Text("Cancel") }
            } else if (state is SteamState.ShowQr) {
                Text("Scan with the Steam Mobile app (Steam Guard → scan QR).", textAlign = TextAlign.Center)
                QrCode(state.url)
                TextButton(modifier = Modifier.buttonRing(), onClick = steam::cancelLogin) { Text("Cancel") }
            } else {
                PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.widthIn(max = 480.dp)) {
                    Tab(modifier = Modifier.focusTint(), selected = tab == 0, onClick = { tab = 0 }, text = { Text("QR code") })
                    Tab(modifier = Modifier.focusTint(), selected = tab == 1, onClick = { tab = 1 }, text = { Text("Password") })
                }
                if (state is SteamState.Failed) {
                    Text(state.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                if (tab == 0) {
                    Text(
                        "Recommended: your password never touches this app.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(modifier = Modifier.buttonRing(), onClick = steam::loginWithQr) { Text("Show QR code") }
                } else {
                    PasswordForm(onSubmit = steam::loginWithPassword)
                }
            }
        }
    }

    when (val p = prompt) {
        is GuardPrompt.DeviceCode -> CodeDialog(
            title = "Steam Guard code",
            body = if (p.previousWrong) "That code was wrong. Enter the current code from the Steam Mobile app."
            else "Enter the code from the Steam Mobile app.",
            onSubmit = steam.authenticator::submitCode,
            onCancel = steam::cancelLogin,
        )
        is GuardPrompt.EmailCode -> CodeDialog(
            title = "Email code",
            body = (if (p.previousWrong) "That code was wrong. " else "") +
                "Enter the code Steam emailed to ${p.email ?: "you"}.",
            onSubmit = steam.authenticator::submitCode,
            onCancel = steam::cancelLogin,
        )
        else -> Unit
    }
}

@Composable
private fun PasswordForm(onSubmit: (String, String) -> Unit) {
    var user by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(user, { user = it }, label = { Text("Steam account name") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            pass, { pass = it }, label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Sent directly to Steam. Only the sign-in token Steam returns is stored.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = { onSubmit(user, pass); pass = "" },
            enabled = user.isNotBlank() && pass.isNotEmpty(),
            modifier = Modifier.align(Alignment.End).buttonRing(),
        ) { Text("Sign in") }
    }
}

@Composable
private fun CodeDialog(title: String, body: String, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(body)
                OutlinedTextField(code, { code = it.take(8) }, singleLine = true, label = { Text("Code") })
            }
        },
        confirmButton = { TextButton(modifier = Modifier.buttonRing(), onClick = { onSubmit(code) }, enabled = code.length >= 5) { Text("Submit") } },
        dismissButton = { TextButton(modifier = Modifier.buttonRing(), onClick = onCancel) { Text("Cancel") } },
    )
}
