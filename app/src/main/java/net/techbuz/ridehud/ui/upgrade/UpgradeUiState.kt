package net.techbuz.ridehud.ui.upgrade

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.entitlement.RideHudTier

enum class BillingUnit { DAY, WEEK, MONTH, YEAR }

sealed interface BillingTerms {
    data object Once : BillingTerms
    data class Recurring(val count: Int, val unit: BillingUnit) : BillingTerms
}

// The purchase closure captures the exact store offer, including its base plan. Never look it up by price or tier.
data class UpgradeOption(
    val tier: RideHudTier,
    val formattedPrice: String,
    val billingPeriod: String?,
    val onPurchase: () -> Unit,
) {
    internal val billingTerms: BillingTerms?
        get() {
            if (formattedPrice.isBlank()) return null
            return when (tier) {
                RideHudTier.FREE -> null
                RideHudTier.PRO_LIFETIME -> if (billingPeriod == null) BillingTerms.Once else null
                RideHudTier.PRO_SUBSCRIPTION -> {
                    val period = billingPeriod?.let { PERIOD.matchEntire(it) } ?: return null
                    val count = period.groupValues[1].toIntOrNull() ?: return null
                    val unit = when (period.groupValues[2]) {
                        "D" -> BillingUnit.DAY
                        "W" -> BillingUnit.WEEK
                        "M" -> BillingUnit.MONTH
                        else -> BillingUnit.YEAR
                    }
                    BillingTerms.Recurring(count, unit)
                }
            }
        }

    internal fun formatTerms(context: Context): String? = when (val terms = billingTerms) {
        null -> null
        BillingTerms.Once -> context.getString(R.string.upgrade_terms_once, formattedPrice)
        is BillingTerms.Recurring -> {
            val pluralRes = when (terms.unit) {
                BillingUnit.DAY -> R.plurals.upgrade_terms_per_days
                BillingUnit.WEEK -> R.plurals.upgrade_terms_per_weeks
                BillingUnit.MONTH -> R.plurals.upgrade_terms_per_months
                BillingUnit.YEAR -> R.plurals.upgrade_terms_per_years
            }
            context.resources.getQuantityString(pluralRes, terms.count, formattedPrice, terms.count)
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
    @StringRes val messageRes: Int? = null,
    val onLoadOffers: (() -> Unit)? = null,
    val onRestore: (() -> Unit)? = null,
    val onClose: () -> Unit = {},
) {
    internal fun forAccess(access: EntitlementState): UpgradeUiState {
        if (access.channel != DistributionChannel.PLAY || !access.billingAvailable) {
            return UpgradeUiState(messageRes = R.string.upgrade_store_unavailable)
        }
        if (busy || loading) {
            return UpgradeUiState(
                busy = busy,
                loading = loading,
                messageRes = messageRes ?: if (loading) R.string.upgrade_checking_prices else R.string.upgrade_waiting_for_play,
            )
        }
        val eligible = options.filter { option ->
            option.billingTerms != null && when (option.tier) {
                RideHudTier.FREE -> false
                RideHudTier.PRO_LIFETIME -> !access.hasAccess(ProFeature.CURVY_SCENIC_ROUTING)
                RideHudTier.PRO_SUBSCRIPTION -> !access.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
            }
        }
        val missing = eligible.isEmpty() && !access.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
        return copy(
            options = eligible,
            // Nothing is left to buy with the subscription, so its prices are not needed.
            onLoadOffers = onLoadOffers.takeUnless { access.tier == RideHudTier.PRO_SUBSCRIPTION },
            messageRes = messageRes ?: R.string.upgrade_prices_unavailable.takeIf { missing },
        )
    }
}

// Kept temporarily for callers outside ui/upgrade until they switch to RideHudTier.planNameRes().
@Deprecated("Use RideHudTier.planNameRes() with stringResource().")
internal val RideHudTier.planName: String
    get() = when (this) {
        RideHudTier.FREE -> "Free"
        RideHudTier.PRO_LIFETIME -> "Lifetime Offline"
        RideHudTier.PRO_SUBSCRIPTION -> "Pro subscription"
    }

internal fun EntitlementState.canEnterStudio(honorUnlocked: Boolean): Boolean =
    hasAccess(ProFeature.THEME_STUDIO) || honorUnlocked
