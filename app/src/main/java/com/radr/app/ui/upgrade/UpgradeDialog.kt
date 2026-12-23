package com.radr.app.ui.upgrade

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier

@Composable
internal fun UpgradeDialog(
    access: EntitlementState,
    store: UpgradeUiState,
    onDismiss: () -> Unit,
) {
    val state = store.forAccess(access)
    LaunchedEffect(access.billingAvailable) { state.onLoadOffers?.invoke() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Radr Pro") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Current plan - ${access.tier.planName}", color = MaterialTheme.colorScheme.primary)
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text("Free includes ${access.freeRegionQuota} regional packs, quarterly updates and standard offline navigation. Guest mode works without an account.")
                for (tier in listOf(RadrTier.PRO_LIFETIME, RadrTier.PRO_SUBSCRIPTION)) {
                    Text(tier.planName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (tier == RadrTier.PRO_LIFETIME) {
                            "Unlimited regional packs, monthly updates, Theme Studio and offline Curvy and Scenic motorcycle routes. Online routing and search still share the Free trial."
                        } else {
                            "All offline features plus online routing and search beyond the trial. Renews automatically until canceled in Google Play."
                        },
                    )
                    for (option in state.options.filter { it.tier == tier }) {
                        Button(onClick = option.onPurchase, modifier = Modifier.fillMaxWidth()) {
                            Text("Choose ${option.terms}")
                        }
                    }
                }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.options.isEmpty() && access.tier != RadrTier.PRO_SUBSCRIPTION) {
                    state.onLoadOffers?.let { TextButton(onClick = it) { Text("Refresh prices") } }
                }
                state.onRestore?.let {
                    OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Restore purchases") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
