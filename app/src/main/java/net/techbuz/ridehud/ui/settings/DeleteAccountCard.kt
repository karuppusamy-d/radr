package net.techbuz.ridehud.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons

@Composable
internal fun DeleteAccountCard(
    email: String,
    googleSignInConfigured: Boolean,
    hasPurchases: Boolean,
    status: String?,
    statusIsInfo: Boolean,
    busy: Boolean,
    onDelete: (password: String) -> Unit,
    onDeleteWithGoogle: () -> Unit,
    onForgotPassword: () -> Unit,
    onCancel: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    // Kept out of saved instance state, like every password.
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.account_delete_heading),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(stringResource(R.string.account_delete_body, email), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.account_delete_local), style = MaterialTheme.typography.bodyMedium)
            if (hasPurchases) {
                Text(
                    stringResource(R.string.account_delete_purchases),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(stringResource(R.string.account_delete_confirm), style = MaterialTheme.typography.bodyMedium)

            OutlinedTextField(
                value = password,
                onValueChange = { password = it.take(128) },
                label = { Text(stringResource(R.string.auth_password_label)) },
                leadingIcon = { Icon(RideHudIcons.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                // Done only closes the keyboard, so that nothing but the button deletes the account.
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) RideHudIcons.EyeOff else RideHudIcons.Eye,
                            contentDescription = stringResource(if (showPassword) R.string.auth_hide_password else R.string.auth_show_password),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onDelete(password)
                },
                enabled = !busy && password.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                ButtonLabel(stringResource(R.string.account_delete_title))
            }
            if (googleSignInConfigured) {
                GoogleSignInButton(enabled = !busy, label = stringResource(R.string.account_delete_google), onClick = onDeleteWithGoogle)
            }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            status?.let { AuthStatusBanner(message = it, isInfo = statusIsInfo) }
            FitRow {
                TextButton(onClick = onCancel, enabled = !busy) { ButtonLabel(stringResource(R.string.common_cancel)) }
                TextButton(onClick = onForgotPassword, enabled = !busy) { ButtonLabel(stringResource(R.string.auth_forgot_password)) }
            }
        }
    }
}
