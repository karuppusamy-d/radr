package com.radr.app.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.R
import com.radr.app.data.account.AccountState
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
    val onSignInEmailPassword: (email: String, password: String) -> Unit,
    val onSignUpEmailPassword: (email: String, password: String, displayName: String?) -> Unit,
    val onSendPasswordReset: (email: String) -> Unit,
    val onContinueAsGuest: () -> Unit,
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
    statusIsInfo: Boolean,
    busy: Boolean,
    actions: AccountActions,
) {
    if (!account.isSignedIn) {
        SignedOutAccount(
            isGuest = account.isGuest,
            firebaseConfigured = account.firebaseConfigured,
            status = status,
            statusIsInfo = statusIsInfo,
            busy = busy,
            actions = actions,
        )
        return
    }
    val synced = account.syncBadge == "Synced" || account.syncBadge == "Signed In"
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
                Button(onClick = actions.onSyncNow, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (account.lastSyncEpochMs != null) "Sync Now" else "Sync") }
                OutlinedButton(onClick = actions.onSignOut, modifier = Modifier.weight(1f)) { Text("Sign Out") }
            }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            status?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsInfo) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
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
private fun SignedOutAccount(
    isGuest: Boolean,
    firebaseConfigured: Boolean,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    actions: AccountActions,
) {
    SurfaceGroup {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (isGuest) "Guest Mode Active" else "Local-First Riding", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                SyncBadge(if (isGuest) "Guest" else "Local Only", SyncTone.GUEST)
            }
            Text(
                "Offline maps, saved places, themes, and the watch HUD all run locally without an account. Sign in with Firebase Email & Password to authenticate your rider account; encrypted cloud sync and Pro receipt linking will connect here once enabled.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    FirebaseEmailPasswordCard(
        firebaseConfigured = firebaseConfigured,
        status = status,
        statusIsInfo = statusIsInfo,
        busy = busy,
        onSignIn = actions.onSignInEmailPassword,
        onSignUp = actions.onSignUpEmailPassword,
        onResetPassword = actions.onSendPasswordReset,
    )

    if (!isGuest) {
        OutlinedButton(onClick = actions.onContinueAsGuest, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Continue as Guest")
        }
    }
}

// First-run welcome and auth screen allowing Firebase email/password login or immediate Guest mode.
@Composable
fun AuthGateScreen(
    firebaseConfigured: Boolean,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onResetPassword: (email: String) -> Unit,
    onContinueAsGuest: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Image(
                painter = painterResource(R.drawable.ic_radr_apex),
                contentDescription = "Radr",
                modifier = Modifier
                    .size(64.dp)
                    .background(colorResource(R.color.apex_background), CircleShape),
            )
            Text("Welcome to Radr", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Offline-first motorcycle and bicycle navigation with a high-contrast Wear OS sidecar HUD.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            FirebaseEmailPasswordCard(
                firebaseConfigured = firebaseConfigured,
                status = status,
                statusIsInfo = statusIsInfo,
                busy = busy,
                onSignIn = onSignIn,
                onSignUp = onSignUp,
                onResetPassword = onResetPassword,
            )

            OutlinedButton(
                onClick = onContinueAsGuest,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Continue as Guest")
            }
            Text(
                "Guest mode gives full access to offline maps, routing, saved places, and Watch Sidecar without creating an account.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun FirebaseEmailPasswordCard(
    firebaseConfigured: Boolean,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onResetPassword: (email: String) -> Unit,
) {
    var createMode by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    // Keep password and visibility out of saved instance state.
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    SurfaceGroup {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !createMode,
                    onClick = {
                        createMode = false
                        password = ""
                        showPassword = false
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Sign In") }
                SegmentedButton(
                    selected = createMode,
                    onClick = {
                        createMode = true
                        password = ""
                        showPassword = false
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Create Account") }
            }

            if (createMode) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it.take(64) },
                    label = { Text("Rider name (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            OutlinedTextField(
                value = email,
                onValueChange = { email = it.take(254) },
                label = { Text("Email") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = password,
                onValueChange = { password = it.take(128) },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                trailingIcon = {
                    TextButton(onClick = { showPassword = !showPassword }) {
                        Text(if (showPassword) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    if (createMode) {
                        onSignUp(email, password, displayName.takeIf { it.isNotBlank() })
                    } else {
                        onSignIn(email, password)
                    }
                },
                enabled = !busy && email.isNotBlank() && password.length >= 6,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (createMode) "Create Account" else "Sign In")
            }

            if (!createMode) {
                TextButton(
                    onClick = { onResetPassword(email) },
                    enabled = !busy && email.isNotBlank(),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Forgot password?")
                }
            }

            if (!firebaseConfigured) {
                Text(
                    "Firebase API key is not configured in this build. Use Guest mode or add FIREBASE_WEB_API_KEY in local.properties.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            status?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsInfo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
