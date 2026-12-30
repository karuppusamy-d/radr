package net.techbuz.ridehud.ui.upgrade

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.ui.i18n.planNameRes

@Composable
internal fun UpgradeDialog(
    access: EntitlementState,
    store: UpgradeUiState,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val state = store.forAccess(access)
    var hasAsked by remember(store.onLoadOffers) { mutableStateOf(false) }
    // Loading is not possible while a checkout is open, as after a rotation, so ask once it is.
    LaunchedEffect(store.onLoadOffers, state.onLoadOffers != null) {
        if (hasAsked) return@LaunchedEffect
        state.onLoadOffers?.let {
            hasAsked = true
            it()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.brand_ridehud_pro)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.upgrade_current_plan, stringResource(access.tier.planNameRes())),
                    color = MaterialTheme.colorScheme.primary,
                )
                state.messageRes?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text(
                    pluralStringResource(
                        R.plurals.upgrade_free_summary,
                        access.freeRegionQuota,
                        access.freeRegionQuota,
                    ),
                )
                for (tier in listOf(RideHudTier.PRO_LIFETIME, RideHudTier.PRO_SUBSCRIPTION)) {
                    Text(stringResource(tier.planNameRes()), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            if (tier == RideHudTier.PRO_LIFETIME) {
                                R.string.upgrade_lifetime_desc
                            } else {
                                R.string.upgrade_subscription_desc
                            },
                        ),
                    )
                    for (option in state.options.filter { it.tier == tier }) {
                        val terms = option.formatTerms(context) ?: continue
                        Button(onClick = option.onPurchase, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.upgrade_choose, terms))
                        }
                    }
                }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (access.tier != RideHudTier.PRO_SUBSCRIPTION) {
                    state.onLoadOffers?.let {
                        TextButton(onClick = it) { Text(stringResource(R.string.upgrade_refresh_prices)) }
                    }
                }
                state.onRestore?.let {
                    OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.upgrade_restore_purchases))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}
