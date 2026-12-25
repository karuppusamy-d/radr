package com.radr.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.R
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.PendingEmailVerification
import com.radr.app.data.account.SyncScope
import com.radr.app.ui.PasswordResetUiState
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.resolvePasswordResetResendEmail
import com.radr.app.ui.components.AvatarBadge
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone

data class AccountActions(
    val onSignInWithGoogle: () -> Unit,
    val onSignInEmailPassword: (email: String, password: String) -> Unit,
    val onSignUpEmailPassword: (email: String, password: String, displayName: String?) -> Unit,
    val onResendVerification: () -> Unit,
    val onCheckVerification: () -> Unit,
    val onApplyVerificationCode: (rawLinkOrCode: String) -> Unit,
    val onCancelVerification: () -> Unit,
    val onOpenPasswordReset: (prefillEmail: String) -> Unit,
    val onClosePasswordReset: () -> Unit,
    val onSendPasswordReset: (email: String) -> Unit,
    val onVerifyPasswordResetCode: (rawLinkOrCode: String) -> Unit,
    val onConfirmPasswordReset: (rawLinkOrCode: String, newPassword: String) -> Unit,
    val onContinueAsGuest: () -> Unit,
    val onSignOut: () -> Unit,
    val onSyncNow: () -> Unit,
    val onAutoSync: (Boolean) -> Unit,
    val onScope: (SyncScope, Boolean) -> Unit,
)

@Composable
fun AccountScreen(
    account: AccountState,
    pendingVerification: PendingEmailVerification?,
    passwordReset: PasswordResetUiState,
    scopeDetails: Map<SyncScope, String>,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    actions: AccountActions,
) {
    if (account.isSignedIn && passwordReset.active) {
        InAppPasswordResetCard(
            state = passwordReset,
            status = status,
            statusIsInfo = statusIsInfo,
            busy = busy,
            backLabel = "Back to Account",
            onSendResetEmail = actions.onSendPasswordReset,
            onVerifyCode = actions.onVerifyPasswordResetCode,
            onConfirmReset = actions.onConfirmPasswordReset,
            onBackToSignIn = actions.onClosePasswordReset,
        )
        return
    }
    if (!account.isSignedIn) {
        SignedOutAccount(
            isGuest = account.isGuest,
            firebaseConfigured = account.firebaseConfigured,
            googleSignInConfigured = account.googleSignInConfigured,
            pendingVerification = pendingVerification,
            passwordReset = passwordReset,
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
            if (account.onlineSessionEnded) {
                Text(
                    "Your online sign-in has ended. Sign in again to use online search, online routes and map downloads. Everything on this phone still works.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                status?.let { AuthStatusBanner(message = it, isInfo = statusIsInfo) }
            }
        }
    }

    if (account.onlineSessionEnded) {
        AuthMethodsPanel(
            firebaseConfigured = account.firebaseConfigured,
            googleSignInConfigured = account.googleSignInConfigured,
            pendingVerification = pendingVerification,
            passwordReset = passwordReset,
            status = status,
            statusIsInfo = statusIsInfo,
            busy = busy,
            onSignInWithGoogle = actions.onSignInWithGoogle,
            onSignIn = actions.onSignInEmailPassword,
            onSignUp = actions.onSignUpEmailPassword,
            onResendVerification = actions.onResendVerification,
            onCheckVerification = actions.onCheckVerification,
            onApplyVerificationCode = actions.onApplyVerificationCode,
            onCancelVerification = actions.onCancelVerification,
            onOpenPasswordReset = actions.onOpenPasswordReset,
            onClosePasswordReset = actions.onClosePasswordReset,
            onSendPasswordReset = actions.onSendPasswordReset,
            onVerifyPasswordResetCode = actions.onVerifyPasswordResetCode,
            onConfirmPasswordReset = actions.onConfirmPasswordReset,
        )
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
    googleSignInConfigured: Boolean,
    pendingVerification: PendingEmailVerification?,
    passwordReset: PasswordResetUiState,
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
                "Offline maps, saved places, themes, and the watch HUD run locally without an account. Sign in with Google or a verified email to link your rider account.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    AuthMethodsPanel(
        firebaseConfigured = firebaseConfigured,
        googleSignInConfigured = googleSignInConfigured,
        pendingVerification = pendingVerification,
        passwordReset = passwordReset,
        status = status,
        statusIsInfo = statusIsInfo,
        busy = busy,
        onSignInWithGoogle = actions.onSignInWithGoogle,
        onSignIn = actions.onSignInEmailPassword,
        onSignUp = actions.onSignUpEmailPassword,
        onResendVerification = actions.onResendVerification,
        onCheckVerification = actions.onCheckVerification,
        onApplyVerificationCode = actions.onApplyVerificationCode,
        onCancelVerification = actions.onCancelVerification,
        onOpenPasswordReset = actions.onOpenPasswordReset,
        onClosePasswordReset = actions.onClosePasswordReset,
        onSendPasswordReset = actions.onSendPasswordReset,
        onVerifyPasswordResetCode = actions.onVerifyPasswordResetCode,
        onConfirmPasswordReset = actions.onConfirmPasswordReset,
    )

    if (!isGuest) {
        FilledTonalButton(
            onClick = actions.onContinueAsGuest,
            enabled = !busy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text("Continue as Guest", fontWeight = FontWeight.SemiBold)
        }
    }
}

// First-run welcome and auth screen allowing Google Sign-In, verified email/password, in-app reset, or instant Guest mode.
@Composable
fun AuthGateScreen(
    firebaseConfigured: Boolean,
    googleSignInConfigured: Boolean,
    pendingVerification: PendingEmailVerification?,
    passwordReset: PasswordResetUiState,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignInWithGoogle: () -> Unit,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onResendVerification: () -> Unit,
    onCheckVerification: () -> Unit,
    onApplyVerificationCode: (rawLinkOrCode: String) -> Unit,
    onCancelVerification: () -> Unit,
    onOpenPasswordReset: (prefillEmail: String) -> Unit,
    onClosePasswordReset: () -> Unit,
    onSendPasswordReset: (email: String) -> Unit,
    onVerifyPasswordResetCode: (rawLinkOrCode: String) -> Unit,
    onConfirmPasswordReset: (rawLinkOrCode: String, newPassword: String) -> Unit,
    onContinueAsGuest: () -> Unit,
) {
    val primaryGlow = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Subtle top ambient accent wash matching the active seed color without reducing legibility.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(primaryGlow, Color.Transparent),
                            center = Offset(x = 540f, y = 140f),
                            radius = 640f,
                        ),
                    ),
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onContinueAsGuest,
                        enabled = !busy,
                    ) {
                        Text("Skip for now", fontWeight = FontWeight.SemiBold)
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_radr_apex),
                            contentDescription = "Radr",
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(colorResource(R.color.apex_background), CircleShape),
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    ) {
                        Text(
                            text = "OFFLINE-FIRST RIDER HUD",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }

                    Text(
                        text = "Welcome to Radr",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Offline navigation for motorcycles and bikes with a high-contrast Wear OS sidecar HUD.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                AuthMethodsPanel(
                    firebaseConfigured = firebaseConfigured,
                    googleSignInConfigured = googleSignInConfigured,
                    pendingVerification = pendingVerification,
                    passwordReset = passwordReset,
                    status = status,
                    statusIsInfo = statusIsInfo,
                    busy = busy,
                    onSignInWithGoogle = onSignInWithGoogle,
                    onSignIn = onSignIn,
                    onSignUp = onSignUp,
                    onResendVerification = onResendVerification,
                    onCheckVerification = onCheckVerification,
                    onApplyVerificationCode = onApplyVerificationCode,
                    onCancelVerification = onCancelVerification,
                    onOpenPasswordReset = onOpenPasswordReset,
                    onClosePasswordReset = onClosePasswordReset,
                    onSendPasswordReset = onSendPasswordReset,
                    onVerifyPasswordResetCode = onVerifyPasswordResetCode,
                    onConfirmPasswordReset = onConfirmPasswordReset,
                )

                FilledTonalButton(
                    onClick = onContinueAsGuest,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Continue as Guest", fontWeight = FontWeight.SemiBold)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = RadrIcons.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "The map, saved places and Watch HUD work without an account. Downloading a region needs one.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun AuthMethodsPanel(
    firebaseConfigured: Boolean,
    googleSignInConfigured: Boolean,
    pendingVerification: PendingEmailVerification?,
    passwordReset: PasswordResetUiState,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignInWithGoogle: () -> Unit,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onResendVerification: () -> Unit,
    onCheckVerification: () -> Unit,
    onApplyVerificationCode: (rawLinkOrCode: String) -> Unit,
    onCancelVerification: () -> Unit,
    onOpenPasswordReset: (prefillEmail: String) -> Unit,
    onClosePasswordReset: () -> Unit,
    onSendPasswordReset: (email: String) -> Unit,
    onVerifyPasswordResetCode: (rawLinkOrCode: String) -> Unit,
    onConfirmPasswordReset: (rawLinkOrCode: String, newPassword: String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Explicit password-reset flow takes precedence even when an unverified account has a pending verification card.
        if (passwordReset.active) {
            InAppPasswordResetCard(
                state = passwordReset,
                status = status,
                statusIsInfo = statusIsInfo,
                busy = busy,
                onSendResetEmail = onSendPasswordReset,
                onVerifyCode = onVerifyPasswordResetCode,
                onConfirmReset = onConfirmPasswordReset,
                onBackToSignIn = onClosePasswordReset,
            )
            return
        }

        if (pendingVerification != null) {
            EmailVerificationCard(
                pending = pendingVerification,
                status = status,
                statusIsInfo = statusIsInfo,
                busy = busy,
                onCheckVerification = onCheckVerification,
                onResend = onResendVerification,
                onApplyCode = onApplyVerificationCode,
                onCancel = onCancelVerification,
            )
            return
        }

        GoogleSignInButton(
            enabled = !busy,
            onClick = onSignInWithGoogle,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = "or with email",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        }

        FirebaseEmailPasswordCard(
            firebaseConfigured = firebaseConfigured,
            googleSignInConfigured = googleSignInConfigured,
            status = status,
            statusIsInfo = statusIsInfo,
            busy = busy,
            onSignIn = onSignIn,
            onSignUp = onSignUp,
            onForgotPassword = onOpenPasswordReset,
        )
    }
}

@Composable
private fun EmailVerificationCard(
    pending: PendingEmailVerification,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onCheckVerification: () -> Unit,
    onResend: () -> Unit,
    onApplyCode: (rawLinkOrCode: String) -> Unit,
    onCancel: () -> Unit,
) {
    var showCodeField by rememberSaveable { mutableStateOf(false) }
    // Keep one-time verification codes out of saved instance state.
    var codeInput by remember { mutableStateOf("") }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RadrIcons.Mail,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Verify your email", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        pending.email,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Text(
                "Open the verification link in your inbox (or tap it to return straight to Radr). Your account stays locked until your email is verified.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = onCheckVerification,
                enabled = !busy,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(10.dp))
                    Text("Checking...", fontWeight = FontWeight.SemiBold)
                } else {
                    Text("I've verified my email", fontWeight = FontWeight.SemiBold)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = onResend,
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Resend email")
                }
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Use another")
                }
            }

            TextButton(
                onClick = { showCodeField = !showCodeField },
                modifier = Modifier.align(Alignment.Start),
            ) {
                Text(if (showCodeField) "Hide verification link/code input" else "Paste verification link or code in-app")
            }

            AnimatedVisibility(visible = showCodeField) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it.take(512) },
                        label = { Text("Verification link or code") },
                        placeholder = { Text("Paste link from email") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FilledTonalButton(
                        onClick = { onApplyCode(codeInput) },
                        enabled = !busy && codeInput.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Verify in-app")
                    }
                }
            }

            AnimatedVisibility(visible = status != null) {
                status?.let { AuthStatusBanner(message = it, isInfo = statusIsInfo) }
            }
        }
    }
}

@Composable
private fun InAppPasswordResetCard(
    state: PasswordResetUiState,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    backLabel: String = "Back to Sign In",
    onSendResetEmail: (email: String) -> Unit,
    onVerifyCode: (rawLinkOrCode: String) -> Unit,
    onConfirmReset: (rawLinkOrCode: String, newPassword: String) -> Unit,
    onBackToSignIn: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var email by rememberSaveable { mutableStateOf(state.email) }
    LaunchedEffect(state.email, state.codeVerified) {
        if (state.email.isNotBlank() && (email.isBlank() || state.codeVerified)) {
            email = state.email
        }
    }
    // Keep one-time reset action codes and new passwords out of saved instance state, and reset input on resend.
    var codeInput by remember(state.oobCode, state.resendCount) { mutableStateOf(state.oobCode) }
    var enterCodeManually by rememberSaveable { mutableStateOf(false) }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val inConfirmStep = state.emailSent || state.codeVerified || state.oobCode.isNotBlank() || enterCodeManually
    val effectiveCode = if (state.codeVerified && state.oobCode.isNotBlank()) state.oobCode else codeInput
    val resendTargetEmail = resolvePasswordResetResendEmail(state, email)
    val passwordsMatch = confirmPassword.isEmpty() || newPassword == confirmPassword
    val canConfirm = !busy && effectiveCode.isNotBlank() && newPassword.length >= 6 && newPassword == confirmPassword
    val fieldShape = RoundedCornerShape(14.dp)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RadrIcons.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (inConfirmStep) "Set new password" else "Reset your password",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (state.codeVerified && state.email.isNotBlank()) {
                            "Verified reset for ${state.email}"
                        } else if (inConfirmStep) {
                            "Complete the reset directly inside Radr"
                        } else {
                            "We'll email a reset link you can open right back in Radr"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!inConfirmStep) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it.take(254) },
                    label = { Text("Email address") },
                    placeholder = { Text("rider@example.com") },
                    leadingIcon = { Icon(RadrIcons.Mail, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = fieldShape,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (!busy && email.isNotBlank()) {
                            focusManager.clearFocus()
                            onSendResetEmail(email)
                        }
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = {
                        focusManager.clearFocus()
                        onSendResetEmail(email)
                    },
                    enabled = !busy && email.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(10.dp))
                        Text("Sending...", fontWeight = FontWeight.SemiBold)
                    } else {
                        Text("Send reset email", fontWeight = FontWeight.SemiBold)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { enterCodeManually = true }, enabled = !busy) {
                        Text("I have a reset link/code")
                    }
                    TextButton(onClick = onBackToSignIn, enabled = !busy) {
                        Text(backLabel)
                    }
                }
            } else {
                if (!state.codeVerified) {
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it.take(512) },
                        label = { Text("Reset link or code from email") },
                        placeholder = { Text("Open link in Radr or paste here") },
                        singleLine = true,
                        shape = fieldShape,
                        trailingIcon = {
                            if (codeInput.isNotBlank()) {
                                TextButton(onClick = { onVerifyCode(codeInput) }, enabled = !busy) {
                                    Text("Check")
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it.take(128) },
                    label = { Text("New password") },
                    leadingIcon = { Icon(RadrIcons.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = fieldShape,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    supportingText = if (newPassword.isNotEmpty() && newPassword.length < 6) {
                        { Text("At least 6 characters") }
                    } else {
                        null
                    },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) RadrIcons.EyeOff else RadrIcons.Eye,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it.take(128) },
                    label = { Text("Confirm new password") },
                    leadingIcon = { Icon(RadrIcons.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = fieldShape,
                    isError = !passwordsMatch,
                    supportingText = if (!passwordsMatch) {
                        { Text("Passwords do not match") }
                    } else {
                        null
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (canConfirm) {
                            focusManager.clearFocus()
                            onConfirmReset(effectiveCode, newPassword)
                        }
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = {
                        focusManager.clearFocus()
                        onConfirmReset(effectiveCode, newPassword)
                    },
                    enabled = canConfirm,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(10.dp))
                        Text("Updating password...", fontWeight = FontWeight.SemiBold)
                    } else {
                        Text("Update Password", fontWeight = FontWeight.SemiBold)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (resendTargetEmail.isNotBlank()) {
                        TextButton(onClick = { onSendResetEmail(resendTargetEmail) }, enabled = !busy) {
                            Text("Resend email")
                        }
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    TextButton(onClick = onBackToSignIn, enabled = !busy) {
                        Text(backLabel)
                    }
                }
            }

            AnimatedVisibility(visible = status != null) {
                status?.let { AuthStatusBanner(message = it, isInfo = statusIsInfo) }
            }
        }
    }
}

@Composable
private fun GoogleSignInButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            GoogleGMark(modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Continue with Google",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// Vector 4-color Google "G" mark drawn with Compose Canvas so no raster asset or icon font is needed.
@Composable
private fun GoogleGMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.21f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)

        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 45f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -10f,
            sweepAngle = 58f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.50f, size.height * 0.50f),
            end = Offset(size.width * 0.94f, size.height * 0.50f),
            strokeWidth = strokeWidth * 0.92f,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
private fun FirebaseEmailPasswordCard(
    firebaseConfigured: Boolean,
    googleSignInConfigured: Boolean,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onForgotPassword: (prefillEmail: String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var createMode by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    // Keep passwords and visibility out of saved instance state.
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val passwordsMatch = !createMode || confirmPassword.isEmpty() || password == confirmPassword
    val canSubmit = !busy &&
        email.isNotBlank() &&
        password.length >= 6 &&
        (!createMode || password == confirmPassword)
    val fieldShape = RoundedCornerShape(14.dp)

    fun submit() {
        if (!canSubmit) return
        focusManager.clearFocus()
        if (createMode) {
            onSignUp(email, password, displayName.takeIf { it.isNotBlank() })
        } else {
            onSignIn(email, password)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AuthModeSwitcher(
                createMode = createMode,
                onSelect = { nextCreate ->
                    if (createMode != nextCreate) {
                        createMode = nextCreate
                        password = ""
                        confirmPassword = ""
                        showPassword = false
                    }
                },
            )

            AnimatedVisibility(
                visible = createMode,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it.take(64) },
                    label = { Text("Rider name (optional)") },
                    leadingIcon = { Icon(RadrIcons.User, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = fieldShape,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            OutlinedTextField(
                value = email,
                onValueChange = { email = it.take(254) },
                label = { Text("Email address") },
                placeholder = { Text("rider@example.com") },
                leadingIcon = { Icon(RadrIcons.Mail, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = fieldShape,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = password,
                onValueChange = { password = it.take(128) },
                label = { Text("Password") },
                leadingIcon = { Icon(RadrIcons.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = fieldShape,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = if (createMode) ImeAction.Next else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                    onDone = { submit() },
                ),
                supportingText = if (createMode && password.isNotEmpty() && password.length < 6) {
                    { Text("At least 6 characters") }
                } else {
                    null
                },
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) RadrIcons.EyeOff else RadrIcons.Eye,
                            contentDescription = if (showPassword) "Hide password" else "Show password",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            AnimatedVisibility(
                visible = createMode,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it.take(128) },
                        label = { Text("Confirm password") },
                        leadingIcon = { Icon(RadrIcons.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        shape = fieldShape,
                        isError = !passwordsMatch,
                        supportingText = if (!passwordsMatch) {
                            { Text("Passwords do not match") }
                        } else {
                            { Text("We'll email a verification link before activating your account") }
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            AnimatedVisibility(
                visible = !createMode,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = {
                            focusManager.clearFocus()
                            onForgotPassword(email)
                        },
                        enabled = !busy,
                    ) {
                        Text("Forgot password?")
                    }
                }
            }

            Button(
                onClick = ::submit,
                enabled = canSubmit,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(if (createMode) "Creating account..." else "Signing in...", fontWeight = FontWeight.SemiBold)
                } else {
                    Text(if (createMode) "Create Account" else "Sign In", fontWeight = FontWeight.SemiBold)
                }
            }

            AnimatedVisibility(
                visible = status != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                status?.let { AuthStatusBanner(message = it, isInfo = statusIsInfo) }
            }

            if (!firebaseConfigured || !googleSignInConfigured) {
                val hint = when {
                    !firebaseConfigured ->
                        "Firebase is not configured in this build. Use Guest mode or add FIREBASE_WEB_API_KEY and FIREBASE_GOOGLE_WEB_CLIENT_ID in local.properties."
                    else ->
                        "Add FIREBASE_GOOGLE_WEB_CLIENT_ID in local.properties to enable Sign in with Google."
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = RadrIcons.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(16.dp),
                        )
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthModeSwitcher(
    createMode: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AuthModeTab(
                label = "Sign In",
                selected = !createMode,
                onClick = { onSelect(false) },
                modifier = Modifier.weight(1f),
            )
            AuthModeTab(
                label = "Create Account",
                selected = createMode,
                onClick = { onSelect(true) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AuthModeTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = fg,
        )
    }
}

@Composable
private fun AuthStatusBanner(
    message: String,
    isInfo: Boolean,
) {
    val container = if (isInfo) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer
    val content = if (isInfo) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = container,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (isInfo) RadrIcons.Info else RadrIcons.Alert,
                contentDescription = null,
                tint = content,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(16.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = content,
            )
        }
    }
}
