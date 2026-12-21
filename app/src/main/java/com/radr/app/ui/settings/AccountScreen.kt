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
import com.radr.app.data.account.SyncScope
import com.radr.app.ui.RadrFormat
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
            googleSignInConfigured = account.googleSignInConfigured,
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
                AuthStatusBanner(message = it, isInfo = statusIsInfo)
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
    googleSignInConfigured: Boolean,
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
                "Offline maps, saved places, themes, and the watch HUD run locally without an account. Sign in with Google or email to link your rider account.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    AuthMethodsPanel(
        firebaseConfigured = firebaseConfigured,
        googleSignInConfigured = googleSignInConfigured,
        status = status,
        statusIsInfo = statusIsInfo,
        busy = busy,
        onSignInWithGoogle = actions.onSignInWithGoogle,
        onSignIn = actions.onSignInEmailPassword,
        onSignUp = actions.onSignUpEmailPassword,
        onResetPassword = actions.onSendPasswordReset,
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

// First-run welcome and auth screen allowing Google Sign-In, Firebase email/password, or instant Guest mode.
@Composable
fun AuthGateScreen(
    firebaseConfigured: Boolean,
    googleSignInConfigured: Boolean,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignInWithGoogle: () -> Unit,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onResetPassword: (email: String) -> Unit,
    onContinueAsGuest: () -> Unit,
) {
    val primaryGlow = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Subtle top ambient accent wash matching the active seed color without reducing legibility.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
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
                            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape),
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
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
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
                    status = status,
                    statusIsInfo = statusIsInfo,
                    busy = busy,
                    onSignInWithGoogle = onSignInWithGoogle,
                    onSignIn = onSignIn,
                    onSignUp = onSignUp,
                    onResetPassword = onResetPassword,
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
                        text = "Maps, offline routing, saved places, and Watch HUD work without an account.",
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
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onSignInWithGoogle: () -> Unit,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String?) -> Unit,
    onResetPassword: (email: String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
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
            onResetPassword = onResetPassword,
        )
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
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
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

        // Red (top-left to top-right)
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        // Yellow (left)
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        // Green (bottom)
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 45f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        // Blue (right + horizontal crossbar)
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
    onResetPassword: (email: String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var createMode by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    // Keep password and visibility out of saved instance state.
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val canSubmit = !busy && email.isNotBlank() && password.length >= 6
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
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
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
                visible = !createMode,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = {
                            focusManager.clearFocus()
                            onResetPassword(email)
                        },
                        enabled = !busy && email.isNotBlank(),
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
