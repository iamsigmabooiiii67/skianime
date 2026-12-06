package com.skianime.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.Image
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.R
import com.skianime.app.data.TrackService
import kotlinx.coroutines.launch

@Composable
internal fun AccountsSection(container: AppContainer) {
    val sessions by container.settings.accounts.sessions.collectAsStateWithLifecycle()
    val connection by container.accounts.state.collectAsStateWithLifecycle()
    val syncEnabled by container.settings.watchSyncEnabled.collectAsStateWithLifecycle()
    val syncStatus by container.watchSync.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var manual by remember { mutableStateOf(false) }
    var launchError by remember { mutableStateOf<String?>(null) }

    SettingsSection("Accounts") {
        Text(
            "Connect your own account to manage your watchlist. Sign-in opens in your browser.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TrackService.entries.forEach { service ->
            val session = sessions[service]
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(
                        painterResource(if (service == TrackService.ANILIST) R.drawable.ic_anilist else R.drawable.ic_myanimelist),
                        contentDescription = "${service.label} logo",
                        modifier = Modifier.size(36.dp)
                    )
                    Text(service.label, style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    when {
                        session == null -> "Not connected"
                        session.expiresAt > 0 && session.expiresAt <= System.currentTimeMillis() && session.refreshToken.isBlank() ->
                            "Session expired. Reconnect your account."
                        session.userName.isNotBlank() -> "Connected as ${session.userName}"
                        else -> "Connected"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !connection.busy,
                        onClick = {
                            launchError = null
                            try {
                                val url = container.accounts.authorizationUrl(service)
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                            } catch (_: ActivityNotFoundException) {
                                container.accounts.browserUnavailable(service)
                            } catch (_: SecurityException) {
                                container.accounts.browserUnavailable(service)
                            } catch (_: java.io.IOException) {
                                launchError = "Could not save the sign-in request. Check device storage and try again."
                            } catch (_: java.security.GeneralSecurityException) {
                                launchError = "Could not access secure account storage. Restart the app and try again."
                            }
                        }
                    ) { Text(if (session == null) "Connect ${service.label}" else "Reconnect") }
                    if (session != null) {
                        TextButton(onClick = {
                            try {
                                container.accounts.disconnect(service)
                            } catch (_: java.io.IOException) {
                                launchError = "Could not remove the saved account. Check device storage and try again."
                            } catch (_: java.security.GeneralSecurityException) {
                                launchError = "Could not access secure account storage. Restart the app and try again."
                            }
                        }) { Text("Disconnect") }
                    }
                }
            }
        }
        if (connection.busy) CircularProgressIndicator()
        (launchError ?: connection.message)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
        }
        Text(
            "Account tokens stay encrypted on this device. AniList requires reconnecting when its token expires. MyAnimeList renews its token automatically when possible.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        PreferenceSwitch(
            title = "Sync watch progress",
            description = "Add started anime as Watching and update completed episode counts. Minute-by-minute resume stays on this device.",
            checked = syncEnabled,
            onCheckedChange = {
                container.settings.setWatchSyncEnabled(it)
                if (it) container.watchSync.syncNow()
            }
        )
        Text(syncStatus, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { container.watchSync.syncNow() }, enabled = syncEnabled && sessions.isNotEmpty()) {
            Text("Sync now")
        }
        AccountPairing(container)
        TextButton(onClick = { manual = !manual }) {
            Text(if (manual) "Hide manual token entry" else "Manual token entry / TV help")
        }
        if (manual) {
            Text(
                "Browser sign-in requires a browser on this device. On a TV without one, you can paste an existing personal access token. Manually entered MAL tokens cannot renew automatically.",
                style = MaterialTheme.typography.bodySmall
            )
            TrackService.entries.forEach { service ->
                var token by remember(service) { mutableStateOf("") }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("${service.label} access token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    enabled = !connection.busy && token.isNotBlank(),
                    onClick = {
                        val input = token
                        token = ""
                        launchError = null
                        scope.launch { container.accounts.importToken(service, input) }
                    }
                ) { Text("Save ${service.label} token") }
            }
        }
    }
}
