package com.radr.app.ui.upgrade

import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.entitlement.RadrTier

// The purchase closure captures the exact store offer, including its base plan. Never look it up by price or tier.
data class UpgradeOption(
    val tier: RadrTier,
    val formattedPrice: String,
    val billingPeriod: String?,
    val onPurchase: () -> Unit,
) {
    internal val terms: String?
        get() {
            if (formattedPrice.isBlank()) return null
            return when (tier) {
                RadrTier.FREE -> null
                RadrTier.PRO_LIFETIME -> if (billingPeriod == null) "$formattedPrice once" else null
                RadrTier.PRO_SUBSCRIPTION -> {
                    val period = billingPeriod?.let { PERIOD.matchEntire(it) } ?: return null
                    val count = period.groupValues[1]
                    val unit = when (period.groupValues[2]) {
                        "D" -> "day"
                        "W" -> "week"
                        "M" -> "month"
                        else -> "year"
                    }
                    if (count == "1") "$formattedPrice per $unit" else "$formattedPrice every $count ${unit}s"
                }
            }
        }

    private companion object {
        val PERIOD = Regex("P([1-9][0-9]*)([DWMY])")
    }
}

data class UpgradeUiState(
    val options: List<UpgradeOption> = emptyList(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val onLoadOffers: (() -> Unit)? = null,
    val onRestore: (() -> Unit)? = null,
) {
    internal fun forAccess(access: EntitlementState): UpgradeUiState {
        if (access.channel != DistributionChannel.PLAY || !access.billingAvailable) {
            return UpgradeUiState(message = "Store purchases are unavailable. You can keep riding offline.")
        }
        if (busy || loading) {
            return UpgradeUiState(
                busy = busy,
                loading = loading,
                message = message ?: if (loading) "Checking prices..." else "Waiting for Google Play...",
            )
        }
        val eligible = options.filter { option ->
            option.terms != null && when (option.tier) {
                RadrTier.FREE -> false
                RadrTier.PRO_LIFETIME -> !access.hasAccess(ProFeature.CURVY_SCENIC_ROUTING)
                RadrTier.PRO_SUBSCRIPTION -> !access.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
            }
        }
        val missing = eligible.isEmpty() && !access.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
        return copy(
            options = eligible,
            message = message ?: if (missing) "Prices are unavailable. You can keep riding offline." else null,
        )
    }
}

internal val RadrTier.planName: String
    get() = when (this) {
        RadrTier.FREE -> "Free"
        RadrTier.PRO_LIFETIME -> "Lifetime Offline"
        RadrTier.PRO_SUBSCRIPTION -> "Pro subscription"
    }

internal fun EntitlementState.canEnterStudio(honorUnlocked: Boolean): Boolean =
    hasAccess(ProFeature.THEME_STUDIO) || honorUnlocked
