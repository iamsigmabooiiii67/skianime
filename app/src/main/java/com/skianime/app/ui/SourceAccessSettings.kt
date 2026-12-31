package com.skianime.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SourceAccessSettings(container: AppContainer) {
    val connected by container.settings.deviceConnected.collectAsStateWithLifecycle()
    var edit by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val managed = container.settings.sourceManaged
    Text(when {
        managed -> "Source access is managed by your organization."
        connected -> "A verified device key is saved on this device."
        else -> "Public and on-device sources work without a key. For a private server, use the device key supplied by its operator."
    }, style = MaterialTheme.typography.bodySmall)
    if (managed) return
    TextButton(onClick = { edit = true }) { Text(if (connected) "Replace device key" else "Add device key") }
    if (connected) TextButton(onClick = { removing = true }) { Text("Remove device key") }
    if (!edit && !removing) return

    // Deliberately neither saveable nor pre-filled. The submitted value lives only in the encrypted vault.
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun close() { key = ""; edit = false; removing = false }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (removing) "Remove device key?" else "Connect to the source server") },
        text = {
            Column {
                if (removing) Text("This device will return to public and on-device sources.")
                else OutlinedTextField(
                    value = key, onValueChange = { key = it.trim().take(64); failed = false },
                    label = { Text("Device key") }, enabled = !busy, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
                )
                if (failed) Text(if (removing) "Could not update device storage."
                    else "Could not verify this key. Check the key and your connection.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (removing || key.isNotBlank()), onClick = {
                busy = true
                scope.launch {
                    try {
                        container.setSourceDeviceKey(if (removing) "" else key)
                        close()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } finally { busy = false }
                }
            }) { Text(if (busy) "Please wait…" else if (removing) "Remove" else "Verify and save") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = ::close) { Text("Cancel") } }
    )
}
