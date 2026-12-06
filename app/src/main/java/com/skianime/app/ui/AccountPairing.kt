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

@Composable
internal fun AccountPairing(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val pairing = remember(container) { PairingController(scope, container.settings.accounts, container.accounts, container.pairing) }
    val state by pairing.state.collectAsStateWithLifecycle()
    val sessions by container.settings.accounts.sessions.collectAsStateWithLifecycle()
    var code by remember { mutableStateOf("") }
    var services by remember { mutableStateOf(TrackService.entries.toSet()) }
    DisposableEffect(pairing) { onDispose { pairing.cancel() } }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Connect TV with your phone", style = MaterialTheme.typography.titleSmall)
        when (state.phase) {
            PairingPhase.IDLE, PairingPhase.COMPLETE, PairingPhase.ERROR -> {
                if (state.message.isNotBlank()) Text(state.message)
                Text("On the TV, create a code. On a signed-in phone, enter that code below. Codes expire in three minutes.",
                    style = MaterialTheme.typography.bodySmall)
                Button(onClick = { pairing.receive() }) { Text("Receive accounts / create TV code") }
                if (sessions.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        sessions.keys.forEach { service ->
                            FilterChip(selected = service in services, onClick = {
                                services = if (service in services) services - service else services + service
                            }, label = { Text(service.label) })
                        }
                    }
                    OutlinedTextField(value = code, onValueChange = { code = it.filter(Char::isDigit).take(8) },
                        label = { Text("Eight-digit TV code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(enabled = code.length == 8 && (services intersect sessions.keys).isNotEmpty(),
                        onClick = { pairing.claim(code, services intersect sessions.keys); code = "" }) { Text("Pair with TV") }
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
