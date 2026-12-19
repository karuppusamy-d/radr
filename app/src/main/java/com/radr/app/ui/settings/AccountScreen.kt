package com.radr.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.SignInMethod
import com.radr.app.data.account.SyncScope
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.AvatarBadge
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone

data class AccountActions(
    val onSignIn: (SignInMethod, String?) -> Unit,
    val onSignOut: () -> Unit,
    val onSyncNow: () -> Unit,
    val onAutoSync: (Boolean) -> Unit,
    val onScope: (SyncScope, Boolean) -> Unit,
)

@Composable
fun AccountScreen(
    account: AccountState,
    scopeDetails: Map<SyncScope, String>,
    status: String?,
    busy: Boolean,
    actions: AccountActions,
) {
    if (!account.isSignedIn) {
        SignedOutAccount(status, busy, actions)
        return
    }
    val synced = account.syncBadge == "Synced"
    SurfaceGroup {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AvatarBadge(account.initials, size = 48)
                Column(modifier = Modifier.weight(1f)) {
                    Text(account.displayName ?: account.email ?: "Radr rider", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    account.email?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    val badge = account.lastSyncEpochMs?.let { "Synced: ${RadrFormat.clock(it)}" } ?: account.syncBadge
                    SyncBadge(badge, if (synced) SyncTone.OK else SyncTone.QUEUED, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.onSyncNow, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (synced) "Sync Now" else "Retry Sync") }
                OutlinedButton(onClick = actions.onSignOut, modifier = Modifier.weight(1f)) { Text("Sign Out") }
            }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }

    SectionHeading("Sync Controls")
    SurfaceGroup {
        RadrListItem(
            title = "Auto-Sync on Wi-Fi / 5G",
            subtitle = "Queues changes automatically while offline",
            onClick = { actions.onAutoSync(!account.autoSync) },
            trailing = { Switch(checked = account.autoSync, onCheckedChange = actions.onAutoSync) },
        )
        SyncScope.entries.forEach { scope ->
            GroupDivider()
            val enabled = scope in account.enabledScopes
            RadrListItem(
                title = scope.title,
                subtitle = scopeDetails[scope],
                onClick = { actions.onScope(scope, !enabled) },
                trailing = { Switch(checked = enabled, onCheckedChange = { actions.onScope(scope, it) }) },
            )
        }
    }
}

@Composable
private fun SignedOutAccount(status: String?, busy: Boolean, actions: AccountActions) {
    var emailStep by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }

    SurfaceGroup {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Local-First Mode Active", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "Offline maps, saved pins, themes and the watch sidecar all work without an account. Signing in would add end-to-end encrypted sync of pins, custom themes and watch preferences.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (emailStep) {
        SurfaceGroup {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Enter your email to receive a passwordless magic link or 6-digit code.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it.take(254) },
                    label = { Text("Email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { actions.onSignIn(SignInMethod.EMAIL, email) }, enabled = !busy && email.isNotBlank(), modifier = Modifier.weight(1f)) {
                        Text("Verify & Sign In")
                    }
                    OutlinedButton(onClick = { emailStep = false }) { Text("Back") }
                }
            }
        }
    } else {
        Button(onClick = { actions.onSignIn(SignInMethod.PASSKEY, null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Continue with Passkey") }
        FilledTonalButton(onClick = { actions.onSignIn(SignInMethod.GOOGLE, null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Continue with Google") }
        OutlinedButton(onClick = { emailStep = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Sign in with Email") }
    }
    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    status?.let {
        SurfaceGroup {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(14.dp))
        }
    }
}
