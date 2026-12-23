package com.skianime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.data.PairingController
import com.skianime.app.data.PairingPhase
import com.skianime.app.data.TrackService
import kotlinx.coroutines.CoroutineScope

// Keep incomplete sign-ins in memory for the lifetime of Settings, including when the row scrolls off screen.
internal class AccountEdits(container: AppContainer, val scope: CoroutineScope) {
    val pairing = PairingController(scope, container.settings.accounts, container.accounts, container.pairing)
    var code by mutableStateOf("")
    var services by mutableStateOf(TrackService.entries.toSet())
    var manual by mutableStateOf(false)
    var launchError by mutableStateOf<String?>(null)
    val tokens = mutableStateMapOf<TrackService, String>()
}

@Composable
internal fun rememberAccountEdits(container: AppContainer): AccountEdits {
    val scope = rememberCoroutineScope()
    val edits = remember(container) { AccountEdits(container, scope) }
    DisposableEffect(edits) { onDispose { edits.pairing.cancel() } }
    return edits
}

@Composable
internal fun AccountPairing(container: AppContainer, edits: AccountEdits) {
    val pairing = edits.pairing
    val state by pairing.state.collectAsStateWithLifecycle()
    val sessions by container.settings.accounts.sessions.collectAsStateWithLifecycle()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Connect TV with your phone", style = MaterialTheme.typography.titleSmall)
        when (state.phase) {
            PairingPhase.IDLE, PairingPhase.COMPLETE, PairingPhase.ERROR -> {
                if (state.message.isNotBlank()) Text(state.message)
                Text("On the TV, create a code. On a signed-in phone, enter that code below. Codes expire in three minutes.",
                    style = MaterialTheme.typography.bodySmall)
                Button(onClick = { pairing.receive() }) { Text("Receive accounts / create TV code") }
                if (sessions.isNotEmpty()) {
                    val services = edits.services
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        sessions.keys.forEach { service ->
                            FilterChip(selected = service in services, onClick = {
                                edits.services = if (service in services) services - service else services + service
                            }, label = { Text(service.label) })
                        }
                    }
                    OutlinedTextField(value = edits.code, onValueChange = { edits.code = it.filter(Char::isDigit).take(8) },
                        label = { Text("Eight-digit TV code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(enabled = edits.code.length == 8 && (services intersect sessions.keys).isNotEmpty(),
                        onClick = { pairing.claim(edits.code, services intersect sessions.keys); edits.code = "" }) { Text("Pair with TV") }
                }
            }
            PairingPhase.CONNECTING -> Text("Connecting...")
            PairingPhase.RECEIVE -> {
                Text(state.code.chunked(4).joinToString(" "), style = MaterialTheme.typography.headlineLarge)
                Text("Enter this code in Settings > Accounts on your signed-in phone.")
            }
            PairingPhase.APPROVE -> {
                Text("${state.device} wants to send accounts to this device.")
                Text("Security number: ${state.challenge}", style = MaterialTheme.typography.titleLarge)
                Text("Approve only when the phone shows the same security number. Shared accounts will replace the matching accounts on this device.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { pairing.approve(true) }) { Text("Approve") }
                    TextButton(onClick = { pairing.approve(false) }) { Text("Decline") }
                }
            }
            PairingPhase.RECEIVING -> Text("Waiting for encrypted accounts, then checking sign-in...")
            PairingPhase.SEND_WAIT, PairingPhase.SEND_READY -> {
                Text("Pairing with ${state.device}")
                Text("Security number: ${state.challenge}", style = MaterialTheme.typography.titleLarge)
                Text("Check that the TV shows this number, then approve on the TV.")
                if (state.phase == PairingPhase.SEND_READY) {
                    Button(onClick = { pairing.send() }) { Text("Send selected accounts securely") }
                } else Text("Waiting for TV approval...")
            }
        }
        if (state.phase !in setOf(PairingPhase.IDLE, PairingPhase.COMPLETE, PairingPhase.ERROR)) {
            TextButton(onClick = { pairing.cancel() }) { Text("Cancel pairing") }
        }
    }
}
