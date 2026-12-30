package net.techbuz.ridehud.ui.upgrade

import android.app.Activity
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementRepository
import net.techbuz.ridehud.data.entitlement.PurchaseController
import net.techbuz.ridehud.data.entitlement.PurchaseStatus
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.entitlement.StoreOffer

@Composable
internal fun rememberUpgradeUiState(
    activity: Activity,
    repository: EntitlementRepository,
    subject: StateFlow<String?>,
): UpgradeUiState {
    val rider by subject.collectAsStateWithLifecycle()
    // A new activity or rider starts afresh, so no request or price of the old one is left.
    return key(activity, repository, rider) {
        val scope = rememberCoroutineScope()
        val states = remember { scope.upgradeStates(repository, subject, rider) { offer -> purchase(activity, offer) } }
        val state by states.collectAsStateWithLifecycle()
        state
    }
}

internal fun CoroutineScope.upgradeStates(
    repository: EntitlementRepository,
    subject: StateFlow<String?>,
    rider: String?,
    checkout: suspend PurchaseController.(StoreOffer) -> Result<Unit>,
): StateFlow<UpgradeUiState> {
    val controller = repository.purchases
    if (controller == null || repository.state.value.channel != DistributionChannel.PLAY) return MutableStateFlow(UpgradeUiState())
    if (rider.isNullOrBlank()) return MutableStateFlow(UpgradeUiState(messageRes = R.string.upgrade_sign_in))
    return UpgradeBilling(this, repository, controller, { subject.value == rider }, checkout).states
}

private val PurchaseStatus.isWaiting: Boolean
    get() = this == PurchaseStatus.LAUNCHED || this == PurchaseStatus.PENDING

private class UpgradeBilling(
    private val scope: CoroutineScope,
    private val repository: EntitlementRepository,
    private val controller: PurchaseController,
    private val isCurrentRider: () -> Boolean,
    private val checkout: suspend PurchaseController.(StoreOffer) -> Result<Unit>,
) {
    private val local: MutableStateFlow<UpgradeUiState> = MutableStateFlow(UpgradeUiState(onLoadOffers = ::load, onRestore = ::restore))

    // The repository keeps its last status, which would greet a rider who opens the plans again much later.
    private var hidesOutcome = !controller.status.value.isWaiting
    private var hasLoaded = false
    val states = combine(local, controller.status, ::render)
        .stateIn(scope, SharingStarted.Eagerly, render(local.value, controller.status.value))

    private fun render(state: UpgradeUiState, status: PurchaseStatus): UpgradeUiState {
        if (status.isWaiting) {
            val message = if (status == PurchaseStatus.PENDING) R.string.upgrade_payment_pending else R.string.upgrade_waiting_for_play
            return state.copy(busy = true, loading = false, messageRes = message)
        }
        if (state.busy || state.loading) return state
        val message = when (status) {
            PurchaseStatus.CANCELED -> R.string.upgrade_canceled.takeUnless { hidesOutcome }
            PurchaseStatus.FAILED -> R.string.upgrade_checkout_failed.takeUnless { hidesOutcome }
            PurchaseStatus.UNVERIFIED -> R.string.upgrade_not_verified
            else -> null
        }
        return state.copy(messageRes = state.messageRes ?: message)
    }

    private fun load() = request(loading = true, failure = R.string.upgrade_prices_failed) {
        // After a rotation the first load comes right after the outcome, which the rider has not seen yet.
        hidesOutcome = hidesOutcome || hasLoaded
        hasLoaded = true
        val options = controller.offers().getOrThrow().map { offer ->
            lateinit var option: UpgradeOption
            option = UpgradeOption(offer.tier, offer.formattedPrice, offer.billingPeriod) {
                // A button of an older list must not buy at a price that is no longer shown.
                if (local.value.forAccess(repository.state.value).options.any { it === option }) purchase(offer)
            }
            option
        }
        local.value = local.value.copy(options = options)
    }

    private fun purchase(offer: StoreOffer) = request(failure = R.string.upgrade_checkout_failed) {
        hidesOutcome = false
        // This only opens Play. The repository unlocks Pro by itself once the purchase is verified.
        controller.checkout(offer).getOrThrow()
    }

    private fun restore() = request(failure = R.string.upgrade_restore_failed) {
        controller.restore().exceptionOrNull()?.let { throw it }
        val message = when {
            controller.status.value == PurchaseStatus.UNVERIFIED -> R.string.upgrade_restore_unverified
            controller.status.value.isWaiting -> null
            repository.state.value.tier == RideHudTier.FREE -> R.string.upgrade_restore_none
            else -> R.string.upgrade_restored
        }
        local.value = local.value.copy(messageRes = message)
    }

    // Marked as busy before anything is launched, so a double tap cannot open two checkouts.
    private fun request(loading: Boolean = false, @StringRes failure: Int, action: suspend () -> Unit) {
        val state = local.value
        val isFree = !state.busy && !state.loading && !controller.status.value.isWaiting
        if (!isFree || !scope.isActive || !isCurrentRider() || !repository.state.value.billingAvailable) return
        local.value = state.copy(
            options = if (loading) emptyList() else state.options,
            busy = !loading,
            loading = loading,
            messageRes = null,
        )
        scope.launch {
            try {
                if (isCurrentRider() && !controller.status.value.isWaiting) action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                local.value = local.value.copy(messageRes = failure)
            } finally {
                local.value = local.value.copy(busy = false, loading = false)
            }
        }
    }
}
